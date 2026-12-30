package bep.hax.mixin;

import bep.hax.modules.SpearCombatAssist;
import meteordevelopment.meteorclient.systems.modules.Modules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "xaero.hud.render.HudRenderer", remap = false)
public class XaeroMinimapGlideMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void onRenderXaeroHud(CallbackInfo ci) {
        Modules modules = Modules.get();
        if (modules == null) return;
        SpearCombatAssist mod = modules.get(SpearCombatAssist.class);
        if (mod != null && mod.shouldHideMinimapNow()) {
            ci.cancel();
        }
    }
}
