package timewalk.mixin;

import net.minecraft.client.particle.ParticleItemPickup;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleItemPickup.class)
abstract class ParticleItemPickupMixin {
    // A frozen pickup can outlive the first world render. The XP orb renderer
    // dereferences options before some render pipelines cache the new view.
    @Inject(method = "renderParticle", at = @At("HEAD"), cancellable = true, require = 0)
    private void timewalk$waitForView(CallbackInfo ci) {
        if (Minecraft.getMinecraft().getRenderManager().options == null) {
            ci.cancel();
        }
    }
}
