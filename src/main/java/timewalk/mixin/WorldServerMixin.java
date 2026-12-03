package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.block.Block;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;

@Mixin(WorldServer.class)
abstract class WorldServerMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void timewalk$schedule(CallbackInfo ci) {
        WorldServer world = (WorldServer) (Object) this;
        var state = TimeWalk.state(world.getMinecraftServer());
        if (state == null) {
            return;
        }
        if (state.worldStep()) {
            state.drain(world);
            return;
        }
        // Always service the chunk data needed by an active player.
        world.getChunkProvider().tick();
        world.getPlayerChunkMap().tick();
        ci.cancel();
    }

    @WrapWithCondition(method = "updateEntities", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/WorldProvider;onWorldUpdateEntities()V"))
    private boolean timewalk$worldProviderStep(WorldProvider provider) {
        var state = TimeWalk.state(((WorldServer) (Object) this).getMinecraftServer());
        return state == null || state.worldStep();
    }

    @Inject(method = {"updateBlockTick", "addBlockEvent"}, at = @At("HEAD"), cancellable = true)
    private void timewalk$preventNewScheduledUpdates(BlockPos pos, Block block, int first, int second, CallbackInfo ci) {
        var state = TimeWalk.state(((WorldServer) (Object) this).getMinecraftServer());
        if (state != null && state.mode() == TemporalMode.REWINDING && !state.rewind().isRestoring()) {
            ci.cancel();
        }
    }
}
