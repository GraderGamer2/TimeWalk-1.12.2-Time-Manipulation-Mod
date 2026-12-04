package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;
import timewalk.rewind.RewindEngine;

@Mixin(Chunk.class)
abstract class ChunkMixin {
    @Unique
    private static RewindEngine timewalk$engine(World world) {
        if (world instanceof WorldServer serverWorld) {
            var state = TimeWalk.state(serverWorld.getMinecraftServer());
            return state == null ? null : state.rewind();
        }
        return null;
    }

    @Inject(method = "setBlockState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;set(IIILnet/minecraft/block/state/IBlockState;)V"))
    private void timewalk$recordBlock(BlockPos pos, IBlockState block, CallbackInfoReturnable<IBlockState> cir) {
        var chunk = (Chunk) (Object) this;
        World world = chunk.getWorld();
        var rewind = timewalk$engine(world);
        if (rewind != null && rewind.isRecording()) {
            rewind.blockChanged((WorldServer) world, pos, chunk.getBlockState(pos), block);
        }
    }

    @Inject(method = "setBlockState", at = @At("HEAD"), cancellable = true)
    private void timewalk$preventLiveMutation(BlockPos pos, IBlockState block, CallbackInfoReturnable<IBlockState> cir) {
        var chunk = (Chunk) (Object) this;
        if (chunk.isLoaded() && chunk.getWorld() instanceof WorldServer world) {
            var state = TimeWalk.state(world.getMinecraftServer());
            if (state != null && state.mode() == TemporalMode.REWINDING && !state.rewind().isRestoring()) {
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
