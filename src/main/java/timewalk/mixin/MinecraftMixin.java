package timewalk.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.particle.ParticleManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/WorldClient;tick()V"))
    private void timewalk$advanceClientWorld(WorldClient world, Operation<Void> original) {
        original.call(world);
        if (ClientTimeline.needsExtraWorldStep()) {
            ClientTimeline.runExtraWorldStep(() -> {
                world.updateEntities();
                original.call(world);
            });
        }
    }

    @WrapOperation(method = "runTick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/particle/ParticleManager;updateEffects()V"))
    private void timewalk$advanceParticles(ParticleManager particles, Operation<Void> original) {
        original.call(particles);
        if (ClientTimeline.needsExtraWorldStep()) {
            original.call(particles);
        }
    }

    @Inject(method = {"clickMouse", "rightClickMouse", "middleClickMouse", "sendClickBlockToController"},
        at = @At("HEAD"), cancellable = true)
    private void timewalk$gateClicks(CallbackInfo ci) {
        var player = ((Minecraft) (Object) this).player;
        if (player != null && ClientTimeline.blocksInteraction(player)) {
            ci.cancel();
        }
    }
}
