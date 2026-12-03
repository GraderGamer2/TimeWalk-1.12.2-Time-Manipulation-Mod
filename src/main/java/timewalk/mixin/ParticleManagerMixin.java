package timewalk.mixin;

import net.minecraft.client.particle.ParticleManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;

@Mixin(ParticleManager.class)
abstract class ParticleManagerMixin {
    @Inject(method = "updateEffects", at = @At("HEAD"), cancellable = true)
    private void timewalk$particleStep(CallbackInfo ci) {
        if (!ClientTimeline.worldStep()) {
            ci.cancel();
        }
    }

    @ModifyVariable(method = {"renderParticles", "renderLitParticles"}, at = @At("HEAD"), argsOnly = true)
    private float timewalk$particlePartial(float partialTicks) {
        return ClientTimeline.rewinding() ? 1.0F : ClientTimeline.partialTick(partialTicks);
    }
}
