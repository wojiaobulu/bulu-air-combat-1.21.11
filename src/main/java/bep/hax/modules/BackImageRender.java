package bep.hax.modules;

import bep.hax.Bep;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.Renderer2D;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.joml.Matrix4f;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public class BackImageRender extends Module {
    public enum ImageDisplayMode {
        BesidePlayer,
        ScreenHUD,
        Both
    }

    private static final Identifier FALLBACK_IMAGE_ID = Identifier.of("bep", "textures/back_image.png");
    private static final double FALLBACK_ASPECT = 417.0 / 385.0;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgBeside = settings.createGroup("Beside Player (3D Occluded)");
    private final SettingGroup sgHud = settings.createGroup("Screen HUD (2D)");

    private final Setting<ImageDisplayMode> displayMode = sgGeneral.add(new EnumSetting.Builder<ImageDisplayMode>()
        .name("back-image-mode")
        .description("BesidePlayer = 3D floating image beside you with real block/body occlusion; ScreenHUD = 2D fixed on screen.")
        .defaultValue(ImageDisplayMode.BesidePlayer)
        .build()
    );

    private final Setting<Integer> imageAlpha = sgGeneral.add(new IntSetting.Builder()
        .name("back-image-alpha")
        .description("Opacity of the displayed image (0-255).")
        .defaultValue(250)
        .range(20, 255)
        .sliderRange(40, 255)
        .build()
    );

    private final Setting<Double> animFps = sgGeneral.add(new DoubleSetting.Builder()
        .name("back-image-fps")
        .description("Animation playback speed (frames per second) when animated frames are loaded.")
        .defaultValue(12.0)
        .range(1.0, 60.0)
        .sliderRange(2.0, 30.0)
        .build()
    );

    // --- Beside Player (True 3D with Depth Occlusion) ---
    private final Setting<Double> worldHeight = sgBeside.add(new DoubleSetting.Builder()
        .name("back-image-scale")
        .description("Height in blocks of the 3D floating image beside you.")
        .defaultValue(1.10)
        .range(0.3, 3.5)
        .sliderRange(0.4, 2.5)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    private final Setting<Double> sideOffset = sgBeside.add(new DoubleSetting.Builder()
        .name("side-image-offset")
        .description("Left/Right offset beside you in blocks (positive = right side, negative = left side).")
        .defaultValue(1.15)
        .range(-3.0, 3.0)
        .sliderRange(-2.5, 2.5)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    private final Setting<Double> forwardOffset = sgBeside.add(new DoubleSetting.Builder()
        .name("back-image-distance")
        .description("Forward/Backward offset in blocks (negative = slightly behind your shoulder so it never blocks view).")
        .defaultValue(-0.35)
        .range(-3.0, 3.0)
        .sliderRange(-2.0, 2.0)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    private final Setting<Double> heightOffset = sgBeside.add(new DoubleSetting.Builder()
        .name("back-image-height")
        .description("Height above your feet (blocks) where the image floats.")
        .defaultValue(1.45)
        .range(0.2, 4.0)
        .sliderRange(0.5, 3.0)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    private final Setting<Boolean> floatBob = sgBeside.add(new BoolSetting.Builder()
        .name("back-image-bob")
        .description("Adds a gentle floating bob animation beside your player.")
        .defaultValue(true)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    private final Setting<Boolean> showInFirstPerson = sgBeside.add(new BoolSetting.Builder()
        .name("back-image-first-person")
        .description("Keep OFF so the image never appears in your first-person gameplay sight (only visible in F5 / Freecam).")
        .defaultValue(false)
        .visible(() -> displayMode.get() != ImageDisplayMode.ScreenHUD)
        .build()
    );

    // --- Screen HUD (2D fixed) ---
    private final Setting<Double> hudX = sgHud.add(new DoubleSetting.Builder()
        .name("back-hud-x")
        .description("Horizontal screen position (0.0 = left, 1.0 = right).")
        .defaultValue(0.90)
        .range(0.0, 1.0)
        .sliderRange(0.0, 1.0)
        .visible(() -> displayMode.get() != ImageDisplayMode.BesidePlayer)
        .build()
    );

    private final Setting<Double> hudY = sgHud.add(new DoubleSetting.Builder()
        .name("back-hud-y")
        .description("Vertical screen position (0.0 = top, 1.0 = bottom).")
        .defaultValue(0.82)
        .range(0.0, 1.0)
        .sliderRange(0.0, 1.0)
        .visible(() -> displayMode.get() != ImageDisplayMode.BesidePlayer)
        .build()
    );

    private final Setting<Double> hudSize = sgHud.add(new DoubleSetting.Builder()
        .name("back-hud-size")
        .description("Height in pixels of the fixed screen HUD image.")
        .defaultValue(130.0)
        .range(30.0, 500.0)
        .sliderRange(40.0, 320.0)
        .visible(() -> displayMode.get() != ImageDisplayMode.BesidePlayer)
        .build()
    );

    private final List<Identifier> animFrames = new ArrayList<>();
    private double currentAspect = FALLBACK_ASPECT;
    private boolean framesLoaded = false;

    public BackImageRender() {
        super(Bep.CATEGORY, "back-image-render", "Displays your custom artwork or animated GIF floating in 3D space beside you with real depth occlusion.");
    }

    @Override
    public void onActivate() {
        loadAnimatedFrames();
    }

    private void loadAnimatedFrames() {
        if (mc == null || mc.getTextureManager() == null) return;
        for (Identifier id : animFrames) {
            mc.getTextureManager().destroyTexture(id);
        }
        animFrames.clear();
        currentAspect = FALLBACK_ASPECT;
        framesLoaded = true;

        File framesDir = new File(MeteorClient.FOLDER, "back_frames");
        if (!framesDir.isDirectory()) return;

        File[] files = framesDir.listFiles((d, name) -> name.toLowerCase().endsWith(".png"));
        if (files == null || files.length == 0) return;

        Arrays.sort(files, Comparator.comparing(File::getName));
        int idx = 0;
        for (File f : files) {
            try (FileInputStream fis = new FileInputStream(f)) {
                NativeImage img = NativeImage.read(fis);
                if (idx == 0 && img.getHeight() > 0) {
                    currentAspect = (double) img.getWidth() / (double) img.getHeight();
                }
                final int frameNum = idx;
                Identifier id = Identifier.of("bep", "dynamic/back_frame_" + frameNum);
                NativeImageBackedTexture tex = new NativeImageBackedTexture(() -> "bep_back_frame_" + frameNum, img);
                mc.getTextureManager().registerTexture(id, tex);
                animFrames.add(id);
                idx++;
            } catch (Exception e) {
                Bep.LOG.warn("Failed to load back_frames image: " + f.getName(), e);
            }
        }
        if (!animFrames.isEmpty()) {
            info("已加载 " + animFrames.size() + " 帧动态贴图！");
        }
    }

    private Identifier getCurrentTextureId() {
        if (!framesLoaded) loadAnimatedFrames();
        if (animFrames.isEmpty()) return FALLBACK_IMAGE_ID;
        double fps = Math.max(1.0, animFps.get());
        int frameIdx = (int) ((System.currentTimeMillis() / (1000.0 / fps)) % animFrames.size());
        return animFrames.get(frameIdx);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (mc.player == null || mc.world == null) return;
        ImageDisplayMode mode = displayMode.get();
        if (mode != ImageDisplayMode.BesidePlayer && mode != ImageDisplayMode.Both) return;

        boolean isFirstPerson = mc.options.getPerspective().isFirstPerson();
        if (isFirstPerson && !showInFirstPerson.get()) return;

        double px = MathHelper.lerp(event.tickDelta, mc.player.lastX, mc.player.getX());
        double py = MathHelper.lerp(event.tickDelta, mc.player.lastY, mc.player.getY());
        double pz = MathHelper.lerp(event.tickDelta, mc.player.lastZ, mc.player.getZ());

        float bodyYaw = MathHelper.lerpAngleDegrees(event.tickDelta, mc.player.lastBodyYaw, mc.player.bodyYaw);
        double rad = Math.toRadians(bodyYaw);

        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);
        double rightX = -Math.cos(rad);
        double rightZ = -Math.sin(rad);

        double bob = floatBob.get() ? (0.07 * Math.sin(System.currentTimeMillis() / 420.0)) : 0.0;
        double wx = px + rightX * sideOffset.get() + fwdX * forwardOffset.get();
        double wy = py + heightOffset.get() + bob;
        double wz = pz + rightZ * sideOffset.get() + fwdZ * forwardOffset.get();

        Identifier texId = getCurrentTextureId();
        float halfH = (float) (worldHeight.get() * 0.5);
        float halfW = (float) (halfH * currentAspect);
        int alpha = imageAlpha.get();
        int light = LightmapTextureManager.MAX_LIGHT_COORDINATE;

        MatrixStack matrices = event.matrices;
        matrices.push();
        matrices.translate(wx - event.offsetX, wy - event.offsetY, wz - event.offsetZ);
        matrices.multiply(mc.gameRenderer.getCamera().getRotation());

        Matrix4f mat = matrices.peek().getPositionMatrix();
        VertexConsumerProvider.Immediate immediate = mc.getBufferBuilders().getEntityVertexConsumers();
        RenderLayer layer = RenderLayers.entityTranslucent(texId);
        VertexConsumer vc = immediate.getBuffer(layer);

        vc.vertex(mat, -halfW,  halfH, 0f).color(255, 255, 255, alpha).texture(0f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, 1f);
        vc.vertex(mat, -halfW, -halfH, 0f).color(255, 255, 255, alpha).texture(0f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, 1f);
        vc.vertex(mat,  halfW, -halfH, 0f).color(255, 255, 255, alpha).texture(1f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, 1f);
        vc.vertex(mat,  halfW,  halfH, 0f).color(255, 255, 255, alpha).texture(1f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, 1f);

        vc.vertex(mat,  halfW,  halfH, 0f).color(255, 255, 255, alpha).texture(1f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, -1f);
        vc.vertex(mat,  halfW, -halfH, 0f).color(255, 255, 255, alpha).texture(1f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, -1f);
        vc.vertex(mat, -halfW, -halfH, 0f).color(255, 255, 255, alpha).texture(0f, 1f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, -1f);
        vc.vertex(mat, -halfW,  halfH, 0f).color(255, 255, 255, alpha).texture(0f, 0f).overlay(OverlayTexture.DEFAULT_UV).light(light).normal(0f, 0f, -1f);

        immediate.draw(layer);
        matrices.pop();
    }

    private void drawHudImage(double x, double y, double w, double h, int alpha) {
        Identifier texId = getCurrentTextureId();
        AbstractTexture tex = mc.getTextureManager().getTexture(texId);
        if (tex == null) return;
        Color tint = new Color(255, 255, 255, alpha);
        Renderer2D.TEXTURE.begin();
        Renderer2D.TEXTURE.texQuad(x, y, w, h, tint);
        Renderer2D.TEXTURE.render(tex.getGlTextureView(), tex.getSampler());
    }

    @EventHandler
    private void onRender2D(Render2DEvent event) {
        if (mc.player == null || mc.world == null) return;
        ImageDisplayMode mode = displayMode.get();
        if (mode == ImageDisplayMode.ScreenHUD || mode == ImageDisplayMode.Both) {
            double h = hudSize.get();
            double w = h * currentAspect;
            double cx = event.screenWidth * hudX.get();
            double cy = event.screenHeight * hudY.get();
            drawHudImage(cx - w / 2.0, cy - h / 2.0, w, h, imageAlpha.get());
        }
    }
}
