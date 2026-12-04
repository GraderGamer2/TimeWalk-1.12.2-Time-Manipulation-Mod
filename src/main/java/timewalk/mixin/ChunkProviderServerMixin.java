package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import timewalk.TimeWalk;

import java.util.Iterator;
import java.util.Set;

@Mixin(ChunkProviderServer.class)
abstract class ChunkProviderServerMixin {
    @Accessor("world") abstract WorldServer timewalk$getWorld();
    @Accessor("droppedChunks") abstract Set<Long> timewalk$getDroppedChunks();

    @Inject(method = "tick", at = @At("HEAD"))
    private void timewalk$refreshChunkUnloads(CallbackInfoReturnable<Boolean> ci) {
        WorldServer world = timewalk$getWorld();
        var state = TimeWalk.worldState(world);
        if (state != null) {
            state.rewind().refreshChunkUnloads(world, timewalk$getDroppedChunks());
        }
    }

    @WrapOperation(method = "tick", at = @At(value = "FIELD",
        target = "Lnet/minecraft/world/chunk/Chunk;unloadQueued:Z", opcode = Opcodes.GETFIELD))
    private boolean timewalk$delayUnload(Chunk chunk, Operation<Boolean> original,
                                         @Share("unloadDelayed") LocalBooleanRef delayed) {
        boolean queued = original.call(chunk);
        WorldServer world = timewalk$getWorld();
        var state = TimeWalk.worldState(world);
        boolean retain = queued && state != null && state.rewind().delayChunkUnload(world, chunk);
        delayed.set(retain);
        return queued && !retain;
    }

    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Ljava/util/Iterator;remove()V"))
    private boolean timewalk$keepPendingUnload(Iterator<?> iterator, @Share("unloadDelayed") LocalBooleanRef delayed) {
        boolean remove = !delayed.get();
        delayed.set(false);
        return remove;
    }

    @WrapWithCondition(method = "getLoadedChunk", at = @At(value = "FIELD",
        target = "Lnet/minecraft/world/chunk/Chunk;unloadQueued:Z", opcode = Opcodes.PUTFIELD))
    private boolean timewalk$preserveUnloadRequest(Chunk chunk, boolean queued) {
        if (!chunk.unloadQueued) {
            return true;
        }
        var state = TimeWalk.worldState(timewalk$getWorld());
        return state == null || !state.rewind().keepsUnloadQueued(chunk);
    }
}
