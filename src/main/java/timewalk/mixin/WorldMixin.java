package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import timewalk.TimeWalk;
import timewalk.client.ClientTimeline;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

@Mixin(World.class)
abstract class WorldMixin {
    @Unique
    private World timewalk$world() {
        return (World) (Object) this;
    }

    @Unique
    private TemporalServer timewalk$server() {
        return TimeWalk.controlledWorld(timewalk$world());
    }

    @Unique
    private boolean timewalk$worldStep() {
        if (timewalk$world().isRemote) {
            return ClientTimeline.worldStep();
        }
        var state = timewalk$server();
        return state == null || state.worldStep();
    }

    @ModifyVariable(method = "updateEntityWithOptionalForce", at = @At("HEAD"), argsOnly = true)
    private boolean timewalk$entityStep(boolean update, Entity entity) {
        if (!update) {
            return false;
        }
        var state = timewalk$server();
        return state == null || state.canSimulate(entity);
    }

    @Inject(method = "updateEntityWithOptionalForce", at = @At("HEAD"), cancellable = true)
    private void timewalk$keepClientInterpolation(Entity entity, boolean update, CallbackInfo ci) {
        if (update && timewalk$world().isRemote && !ClientTimeline.canSimulate(entity)) {
            ci.cancel();
        }
    }

    @Inject(method = "spawnEntity", at = @At("HEAD"), cancellable = true)
    private void timewalk$preventNewEntitiesWhileRewinding(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        var state = timewalk$server();
        if (state != null && state.rewind().blocksLiveWrite((WorldServer) timewalk$world(), entity.getPosition())) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "setTileEntity", at = @At("HEAD"), cancellable = true)
    private void timewalk$preventNewTilesWhileRewinding(BlockPos pos, TileEntity tile, CallbackInfo ci) {
        var state = timewalk$server();
        if (state != null && state.rewind().blocksLiveWrite((WorldServer) timewalk$world(), pos)) {
            ci.cancel();
        }
    }

    @Inject(method = "removeTileEntity", at = @At("HEAD"), cancellable = true)
    private void timewalk$preventRemovingTilesWhileRewinding(BlockPos pos, CallbackInfo ci) {
        var state = timewalk$server();
        if (state != null && state.rewind().blocksLiveWrite((WorldServer) timewalk$world(), pos)) {
            ci.cancel();
        }
    }

    @WrapWithCondition(method = "updateEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ITickable;update()V"))
    private boolean timewalk$tileStep(ITickable tile) {
        return timewalk$worldStep();
    }

    @WrapWithCondition(method = "updateEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/Entity;onUpdate()V"))
    private boolean timewalk$weatherEntityStep(Entity entity) {
        return timewalk$worldStep();
    }

    @WrapWithCondition(method = "updateEntities", at = @At(value = "FIELD",
        target = "Lnet/minecraft/entity/Entity;ticksExisted:I", opcode = org.objectweb.asm.Opcodes.PUTFIELD))
    private boolean timewalk$weatherEntityAge(Entity entity, int ticks) {
        return timewalk$worldStep();
    }

    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;updateWeather()V"))
    private boolean timewalk$weatherStep(World world) {
        return timewalk$worldStep();
    }

    @Inject(method = "neighborChanged", at = @At("HEAD"), cancellable = true)
    private void timewalk$deferNeighbor(BlockPos position, Block block, BlockPos source, CallbackInfo ci) {
        timewalk$neighbor(position, block, source, false, ci);
    }

    @Inject(method = "observedNeighborChanged", at = @At("HEAD"), cancellable = true)
    private void timewalk$deferObserver(BlockPos position, Block block, BlockPos source, CallbackInfo ci) {
        timewalk$neighbor(position, block, source, true, ci);
    }

    @Unique
    private void timewalk$neighbor(BlockPos position, Block block, BlockPos source, boolean observer, CallbackInfo ci) {
        var state = timewalk$server();
        if (state != null && !state.worldStep()
            && (state.rewind().isRestoring() || state.rewind().blocksLiveWrite((WorldServer) timewalk$world(), position)
                || state.defer((WorldServer) timewalk$world(),
                new DeferredUpdate.Neighbor(position, block, source, observer)))) {
            ci.cancel();
        }
    }
}
