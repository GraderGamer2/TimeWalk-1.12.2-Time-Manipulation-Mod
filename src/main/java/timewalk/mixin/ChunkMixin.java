package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.IChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;
import timewalk.rewind.ChunkHistoryAccess;
import timewalk.rewind.RewindEngine;

@Mixin(Chunk.class)
abstract class ChunkMixin implements ChunkHistoryAccess {
    @Unique
    private Object timewalk$historyIdentity;
    @Unique
    private Object timewalk$terrainIdentity;

    @Override
    public Object timewalk$historyIdentity() {
        if (timewalk$historyIdentity == null) {
            timewalk$historyIdentity = new Object();
        }
        return timewalk$historyIdentity;
    }

    @Override
    public Object timewalk$terrainIdentity() {
        if (timewalk$terrainIdentity == null) {
            timewalk$terrainIdentity = new Object();
        }
        return timewalk$terrainIdentity;
    }

    @Inject(method = "onUnload", at = @At("HEAD"))
    private void timewalk$discardHistoryIdentity(CallbackInfo ci) {
        timewalk$historyIdentity = null;
        timewalk$terrainIdentity = null;
    }

    @WrapMethod(method = "populate(Lnet/minecraft/world/gen/IChunkGenerator;)V")
    private void timewalk$populate(IChunkGenerator generator, Operation<Void> original) {
        Chunk chunk = (Chunk) (Object) this;
        var state = TimeWalk.worldState(chunk.getWorld());
        if (state == null) {
            original.call(generator);
        } else {
            if (!chunk.isTerrainPopulated()) {
                timewalk$terrainIdentity = null;
            }
            state.rewind().populateChunk(chunk, () -> original.call(generator));
        }
    }

    @Unique
    private static RewindEngine timewalk$engine(World world) {
        var state = TimeWalk.worldState(world);
        return state == null ? null : state.rewind();
    }

    @Inject(method = "setBlockState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;set(IIILnet/minecraft/block/state/IBlockState;)V"))
    private void timewalk$recordBlock(BlockPos pos, IBlockState block, CallbackInfoReturnable<IBlockState> cir) {
        var chunk = (Chunk) (Object) this;
        World world = chunk.getWorld();
        var rewind = timewalk$engine(world);
        if (rewind != null && chunk.isLoaded() && (rewind.isRecording() || rewind.isPopulating())) {
            rewind.blockChanged(chunk, pos, chunk.getBlockState(pos), block);
        }
    }

    @Inject(method = "setBlockState", at = @At("HEAD"), cancellable = true)
    private void timewalk$preventLiveMutation(BlockPos pos, IBlockState block, CallbackInfoReturnable<IBlockState> cir) {
        var chunk = (Chunk) (Object) this;
        if (chunk.isLoaded() && chunk.getWorld() instanceof WorldServer world) {
            var state = TimeWalk.worldState(world);
            if (state != null && state.mode() == TemporalMode.REWINDING
                && !state.rewind().isRestoring() && !state.rewind().isPopulating()) {
                cir.setReturnValue(null);
            }
        }
    }

    @WrapWithCondition(method = "setBlockState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/block/Block;breakBlock(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;)V"))
    private boolean timewalk$breakCallback(Block block, World world, BlockPos pos, IBlockState previous) {
        var rewind = timewalk$engine(world);
        return rewind == null || !rewind.isRestoring();
    }

    @WrapWithCondition(method = "setBlockState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/block/Block;onBlockAdded(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;)V"))
    private boolean timewalk$placementCallback(Block block, World world, BlockPos pos, IBlockState current) {
        var rewind = timewalk$engine(world);
        return rewind == null || !rewind.isRestoring();
    }
}
