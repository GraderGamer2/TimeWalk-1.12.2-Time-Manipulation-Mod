package timewalk.mixin;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.storage.WorldInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;

@Mixin(WorldClient.class)
abstract class WorldClientMixin {
    @Unique private long timewalk$time;
    @Unique private long timewalk$totalTime;

    @Inject(method = "tick", at = @At("HEAD"))
    private void timewalk$clockStart(CallbackInfo ci) {
        WorldClient world = (WorldClient) (Object) this;
        if (!ClientTimeline.worldStep()) {
            timewalk$time = world.getWorldTime();
            timewalk$totalTime = world.getTotalWorldTime();
        }
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void timewalk$clockEnd(CallbackInfo ci) {
        if (!ClientTimeline.worldStep()) {
            WorldInfo info = ((WorldClient) (Object) this).getWorldInfo();
            info.setWorldTime(timewalk$time);
            info.setWorldTotalTime(timewalk$totalTime);
        }
    }

    @Inject(method = "doVoidFogParticles", at = @At("HEAD"), cancellable = true)
    private void timewalk$gateAmbient(int x, int y, int z, CallbackInfo ci) {
        if (!ClientTimeline.worldStep()) {
            ci.cancel();
        }
    }
}
