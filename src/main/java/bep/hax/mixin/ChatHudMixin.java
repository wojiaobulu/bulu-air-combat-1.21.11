package bep.hax.mixin;
import net.minecraft.text.Text;
import bep.hax.modules.AntiToS;
import bep.hax.modules.SpearCombatAssist;
import bep.hax.modules.livemessage.LiveMessage;
import bep.hax.modules.livemessage.gui.LivemessageGui;
import bep.hax.modules.livemessage.util.LivemessageUtil;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.ChatHudLine;
import net.minecraft.client.gui.hud.MessageIndicator;
import net.minecraft.network.message.MessageSignatureData;
import net.minecraft.text.MutableText;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import net.minecraft.client.gui.hud.ChatHud;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
@Mixin(ChatHud.class)
public class ChatHudMixin {
    @Shadow @Final private List<ChatHudLine.Visible> visibleMessages;
    @Shadow private int scrolledLines;

    private static final class FlightToast {
        final List<net.minecraft.text.OrderedText> lines;
        final long createdMs;
        FlightToast(List<net.minecraft.text.OrderedText> lines, long createdMs) {
            this.lines = lines;
            this.createdMs = createdMs;
        }
    }

    private final Deque<FlightToast> flightToasts = new ArrayDeque<>();
    private final Deque<Long> toastRateWindow = new ArrayDeque<>();

    @Inject(method = "addMessage(Lnet/minecraft/text/Text;Lnet/minecraft/network/message/MessageSignatureData;Lnet/minecraft/client/gui/hud/MessageIndicator;)V", at = @At("TAIL"))
    private void onFlightToastAddMessage(Text message, MessageSignatureData signature, MessageIndicator indicator, CallbackInfo ci) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || !mc.player.isGliding()) return;
        Modules modules = Modules.get();
        if (modules == null) return;
        SpearCombatAssist mod = modules.get(SpearCombatAssist.class);
        if (mod == null || !mod.isSleekMinimapChatActive()) return;

        long now = System.currentTimeMillis();
        // Strict rate limit: at most 5 popup notifications per 1 second!
        while (!toastRateWindow.isEmpty() && now - toastRateWindow.peekFirst() >= 1000L) {
            toastRateWindow.removeFirst();
        }
        if (toastRateWindow.size() >= 5) return;
        toastRateWindow.addLast(now);

        // Dynamically compute max wrap width so toasts stay 100% inside the clear right corridor
        // (strictly to the right of the center Aircraft HUD's ALT/PIT/VSI tape at cx + 146!)
        float scale = mod.getSleekChatScale();
        int sw = mc.getWindow().getScaledWidth();
        int hudRightEdge = (sw / 2) + 148;
        int availScreenW = Math.max(78, sw - hudRightEdge - 10);
        int wrapLogicalW = Math.max(105, (int) ((availScreenW - 10) / Math.max(0.45f, scale)));

        List<net.minecraft.text.OrderedText> wrapped = mc.textRenderer.wrapLines(message, wrapLogicalW);
        if (wrapped.isEmpty()) return;
        // Keep up to 3 lines per toast so long messages stay readable without flooding the screen
        List<net.minecraft.text.OrderedText> clipped = wrapped.size() > 3 ? wrapped.subList(0, 3) : wrapped;
        flightToasts.addLast(new FlightToast(new ArrayList<>(clipped), now));
        while (flightToasts.size() > 5) {
            flightToasts.removeFirst();
        }
    }

    @Inject(method = "getWidth()I", at = @At("HEAD"), cancellable = true)
    private void onGetSleekChatWidth(CallbackInfoReturnable<Integer> cir) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || !mc.player.isGliding()) return;
        Modules modules = Modules.get();
        if (modules == null) return;
        SpearCombatAssist mod = modules.get(SpearCombatAssist.class);
        if (mod != null && mod.isSleekMinimapChatActive()) {
            cir.setReturnValue(255);
        }
    }

    @Inject(
        method = "render(Lnet/minecraft/client/gui/DrawContext;Lnet/minecraft/client/font/TextRenderer;IIIZZ)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void onRenderSleekMinimapChat(DrawContext ctx, TextRenderer textRenderer, int currentTick, int mouseX, int mouseY, boolean focused, boolean bl, CallbackInfo ci) {
        MinecraftClient mc = MinecraftClient.getInstance();
        // Non-flight mode (on ground): keep 100% normal vanilla bottom-left chat box!
        if (mc.player == null || !mc.player.isGliding()) {
            if (!flightToasts.isEmpty()) flightToasts.clear();
            return;
        }
        Modules modules = Modules.get();
        if (modules == null) return;
        SpearCombatAssist mod = modules.get(SpearCombatAssist.class);
        if (mod == null || !mod.isSleekMinimapChatActive()) return;

        ci.cancel();
        float scale = mod.getSleekChatScale();
        int sw = ctx.getScaledWindowWidth();
        int sh = ctx.getScaledWindowHeight();

        // In flight mode & unfocused: render incoming messages as sleek temporary popup toast pills
        // in the BOTTOM-RIGHT corner (stacked cleanly upward right above the bottom-right status panel, max 5/sec)!
        if (!focused) {
            long now = System.currentTimeMillis();
            long lifeMs = 3600L;
            Iterator<FlightToast> it = flightToasts.iterator();
            while (it.hasNext()) {
                if (now - it.next().createdMs >= lifeMs) it.remove();
            }
            if (flightToasts.isEmpty()) return;

            List<FlightToast> ordered = new ArrayList<>(flightToasts);
            // Strictly stay inside the clear right-hand corridor (right of ALT/PIT/VSI at cx + 148!)
            int hudRightEdge = (sw / 2) + 148;
            int maxScreenW = Math.max(78, sw - hudRightEdge - 10);
            int maxLogicalW = Math.max(115, (int) (maxScreenW / Math.max(0.45f, scale)));
            int curBottomY = sh - 68;
            int minTopY = 112; // stay cleanly below top-right fuel + totem + shifted potion status icons
            for (int tIdx = ordered.size() - 1; tIdx >= 0; tIdx--) {
                FlightToast toast = ordered.get(tIdx);
                long age = now - toast.createdMs;
                float slide = age < 160L ? (age / 160.0f) : 1.0f;
                float fade = age > (lifeMs - 650L) ? MathHelper.clamp((lifeMs - age) / 650.0f, 0.0f, 1.0f) : slide;
                if (fade <= 0.03f) continue;

                int maxW = 50;
                for (net.minecraft.text.OrderedText ot : toast.lines) {
                    int w = textRenderer.getWidth(ot);
                    if (w > maxW) maxW = w;
                }
                int logicalW = Math.min(maxLogicalW, maxW + 12);
                int logicalH = 6 + toast.lines.size() * 10;
                int screenW = Math.round(logicalW * scale);
                int screenH = Math.round(logicalH * scale);
                int drawY = curBottomY - screenH;
                if (drawY < minTopY) break;

                float slideOffX = (1.0f - slide) * 20.0f; // smooth slide-in from right edge
                int drawX = Math.max(hudRightEdge + 2, sw - screenW - 8);
                int bgA = MathHelper.clamp((int) (182 * fade), 14, 195);
                int accentA = MathHelper.clamp((int) (240 * fade), 18, 245);
                int borderA = MathHelper.clamp((int) (135 * fade), 12, 160);
                int textA = MathHelper.clamp((int) (255 * fade), 14, 255);

                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(drawX + slideOffX, drawY);
                ctx.getMatrices().scale(scale, scale);

                ctx.fill(0, 0, logicalW, logicalH, (bgA << 24) | 0x0A1018);
                ctx.fill(0, 0, logicalW, 1, (borderA << 24) | 0x48D8FF);
                ctx.fill(0, logicalH - 1, logicalW, logicalH, (borderA << 24) | 0x1E3A52);
                ctx.fill(0, 0, 1, logicalH, (borderA << 24) | 0x264A66);
                // Glowing cyan right accent bar anchored to right edge
                ctx.fill(logicalW - 2, 0, logicalW, logicalH, (accentA << 24) | 0x38E8FF);

                for (int i = 0; i < toast.lines.size(); i++) {
                    ctx.drawText(textRenderer, toast.lines.get(i), 5, 3 + i * 10, (textA << 24) | 0x00FFFFFF, true);
                }
                ctx.getMatrices().popMatrix();

                curBottomY = drawY - 3;
            }
            return;
        }

        // Focused while gliding (player opened chat to type/read): show sleek compact glass panel cleanly in bottom-right above status card
        if (visibleMessages == null || visibleMessages.isEmpty()) return;
        int maxLines = 12;
        int total = visibleMessages.size();
        int startIdx = MathHelper.clamp(scrolledLines, 0, Math.max(0, total - 1));
        List<ChatHudLine.Visible> toDraw = new ArrayList<>();
        for (int i = 0; i < maxLines && (startIdx + i) < total; i++) {
            toDraw.add(visibleMessages.get(startIdx + i));
        }
        if (toDraw.isEmpty()) return;

        int lineH = 10;
        int padX = 6;
        int padY = 4;
        int headerH = 11;
        int maxTextW = 120;
        for (ChatHudLine.Visible l : toDraw) {
            int w = textRenderer.getWidth(l.content());
            if (w > maxTextW) maxTextW = w;
        }
        int logicalW = Math.min(264, maxTextW + padX * 2 + 4);
        int logicalH = headerH + padY * 2 + toDraw.size() * lineH;
        int screenW = Math.round(logicalW * scale);
        int screenH = Math.round(logicalH * scale);
        int boxX = sw - screenW - 8;
        int boxY = Math.max(82, sh - 56 - screenH);

        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(boxX, boxY);
        ctx.getMatrices().scale(scale, scale);

        ctx.fill(0, 0, logicalW, logicalH, 0xCC0A0F18);
        ctx.fill(0, 0, logicalW, 1, 0xDC48D8FF);
        ctx.fill(0, logicalH - 1, logicalW, logicalH, 0xC0204058);
        ctx.fill(0, 0, 1, logicalH, 0xC0285068);
        ctx.fill(logicalW - 2, 0, logicalW, logicalH, 0xF538E8FF);
        ctx.fill(1, 1, logicalW - 2, headerH, 0x66122436);
        ctx.drawText(textRenderer, "◈ COMMS · 飞行通讯", 6, 2, 0xFF70F4FF, true);

        int count = toDraw.size();
        for (int idx = 0; idx < count; idx++) {
            int rev = count - 1 - idx;
            ctx.drawText(textRenderer, toDraw.get(rev).content(), padX, headerH + padY + idx * lineH, 0xFFFFFFFF, true);
        }
        ctx.getMatrices().popMatrix();
    }
    @Inject(method = "addMessage(Lnet/minecraft/text/Text;Lnet/minecraft/network/message/MessageSignatureData;Lnet/minecraft/client/gui/hud/MessageIndicator;)V", at = @At("HEAD"), cancellable = true)
    private void onLivemessageAddMessage(Text message, MessageSignatureData signature, MessageIndicator indicator, CallbackInfo ci) {
        if (!LiveMessage.INSTANCE.isActive()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        String messageText = message.getString();
        for (java.util.regex.Pattern pattern : LivemessageUtil.FROM_PATTERNS) {
            Matcher matcher = pattern.matcher(messageText);
            if (matcher.find()) {
                String username = matcher.group(1);
                String msg = matcher.group(2);
                boolean shouldHide = LivemessageGui.newMessage(username, msg, false);
                if (shouldHide) {
                    ci.cancel();
                }
                return;
            }
        }
        for (java.util.regex.Pattern pattern : LivemessageUtil.TO_PATTERNS) {
            Matcher matcher = pattern.matcher(messageText);
            if (matcher.find()) {
                String username = matcher.group(1);
                String msg = matcher.group(2);
                boolean shouldHide = LivemessageGui.newMessage(username, msg, true);
                if (shouldHide) {
                    ci.cancel();
                }
                return;
            }
        }
    }
    @ModifyVariable(
        method = "addMessage(Lnet/minecraft/text/Text;Lnet/minecraft/network/message/MessageSignatureData;Lnet/minecraft/client/gui/hud/MessageIndicator;)V",
        at = @At("HEAD"),
        argsOnly = true
    )
    private Text censorChatMessage(Text message) {
        Modules modules = Modules.get();
        if (modules == null) return message;
        AntiToS antiToS = modules.get(AntiToS.class);
        if (!antiToS.isActive()) return message;
        MutableText mText = Text.literal(antiToS.censorText(message.getString()));
        return (antiToS.containsBlacklistedText(message.getString()) ? mText.setStyle(message.getStyle()) : message);
    }
    @Inject(method = "addMessage(Lnet/minecraft/text/Text;)V", at = @At("HEAD"), cancellable = true)
    private void maybeCancelAddMessage(Text message, CallbackInfo ci) {
        Modules modules = Modules.get();
        if (modules == null) return;
        AntiToS antiToS = modules.get(AntiToS.class);
        if (!antiToS.isActive()) return;
        if (antiToS.chatMode.get() == AntiToS.ChatMode.Remove && antiToS.containsBlacklistedText(message.getString())) ci.cancel();
    }
}