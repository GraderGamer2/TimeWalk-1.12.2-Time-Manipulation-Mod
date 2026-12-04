package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.block.Block;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;
import timewalk.world.TemporalServer;

@Mixin(WorldServer.class)
abstract class WorldServerMixin {
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void timewalk$schedule(CallbackInfo ci) {
        WorldServer world = (WorldServer) (Object) this;
        var state = TimeWalk.worldState(world);
        if (state == null) {
            return;
        }
        if (state.worldStep()) {
            state.drain(world);
            return;
        }
        // Always service the chunk data needed by an active player.
        state.serviceChunks(() -> {
            world.getChunkProvider().tick();
            world.getPlayerChunkMap().tick();
        });
        ci.cancel();
    }

    @WrapWithCondition(method = "updateEntities", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/WorldProvider;onWorldUpdateEntities()V"))
    private boolean timewalk$worldProviderStep(WorldProvider provider) {
        var state = timewalk$state();
        return state == null || state.worldStep();
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/chunk/IChunkProvider;tick()Z"))
    private boolean timewalk$serviceChunkProvider(IChunkProvider provider, Operation<Boolean> original) {
        var state = timewalk$state();
        return (state == null || !state.isExtraWorldStep()) && original.call(provider);
    }

    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/management/PlayerChunkMap;tick()V"))
    private boolean timewalk$servicePlayerChunks(PlayerChunkMap map) {
        var state = timewalk$state();
        return state == null || !state.isExtraWorldStep();
    }

    @Inject(method = {"updateBlockTick", "addBlockEvent"}, at = @At("HEAD"), cancellable = true)
    private void timewalk$preventNewScheduledUpdates(BlockPos pos, Block block, int first, int second, CallbackInfo ci) {
        var state = timewalk$state();
        if (state != null && state.mode() == TemporalMode.REWINDING
            && !state.rewind().isRestoring() && !state.rewind().isPopulating()) {
            ci.cancel();
        }
    }

    @Unique
    private TemporalServer timewalk$state() {
        return TimeWalk.worldState((WorldServer) (Object) this);
    }
}
