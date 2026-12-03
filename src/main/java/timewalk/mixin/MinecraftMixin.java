package timewalk.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = {"clickMouse", "rightClickMouse", "middleClickMouse", "sendClickBlockToController"},
        at = @At("HEAD"), cancellable = true)
    private void timewalk$gateClicks(CallbackInfo ci) {
        var player = ((Minecraft) (Object) this).player;
        if (player != null && ClientTimeline.blocksInteraction(player)) {
            ci.cancel();
        }
    }
}
