package timewalk.mixin;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.play.client.CPacketPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;

@Mixin(NetHandlerPlayServer.class)
abstract class NetHandlerPlayServerMixin {
    @Unique
    private static final String THREAD_CHECK =
        "Lnet/minecraft/network/PacketThreadUtil;checkThreadAndEnqueue(Lnet/minecraft/network/Packet;Lnet/minecraft/network/INetHandler;Lnet/minecraft/util/IThreadListener;)V";

    @Unique private CPacketPlayer timewalk$pendingMove;

    @Unique
    private EntityPlayerMP timewalk$player() {
        return ((NetHandlerPlayServer) (Object) this).player;
    }

    @Inject(method = "processPlayer", at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void timewalk$gateMove(CPacketPlayer packet, CallbackInfo ci) {
        var player = timewalk$player();
        var state = TimeWalk.state(player.getServer());
        if (state != null && !state.canSimulate(player)) {
            timewalk$pendingMove = state.mode() == TemporalMode.SLOWED ? packet : null;
            ci.cancel();
        } else {
            timewalk$pendingMove = null;
        }
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void timewalk$applyPendingMove(CallbackInfo ci) {
        if (timewalk$pendingMove == null) {
            return;
        }
        var player = timewalk$player();
        var state = TimeWalk.state(player.getServer());
        if (state == null || state.mode() != TemporalMode.SLOWED) {
            timewalk$pendingMove = null;
        } else if (state.canSimulate(player)) {
            CPacketPlayer packet = timewalk$pendingMove;
            timewalk$pendingMove = null;
            ((NetHandlerPlayServer) (Object) this).processPlayer(packet);
        }
    }

    @Inject(method = {"processVehicleMove", "processInput", "processSteerBoat", "processPlayerAbilities",
        "processEntityAction"}, at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void timewalk$gatePhysicsPackets(CallbackInfo ci) {
        var player = timewalk$player();
        var state = TimeWalk.state(player.getServer());
        if (state != null && (!state.canSimulate(player)
            || (state.mode() == TemporalMode.REWINDING && player.isRiding()))) {
            ci.cancel();
        }
    }

    @Inject(method = {"processPlayerDigging", "processTryUseItemOnBlock", "processTryUseItem", "processUseEntity",
        "processHeldItemChange", "processCloseWindow", "processClickWindow", "func_194308_a",
        "processEnchantItem", "processCreativeInventoryAction", "processUpdateSign", "processCustomPayload",
        "handleSpectate"}, at = @At(value = "INVOKE", target = THREAD_CHECK, shift = At.Shift.AFTER), cancellable = true)
    private void timewalk$gateInteraction(CallbackInfo ci) {
        var player = timewalk$player();
        var state = TimeWalk.state(player.getServer());
        if (state != null && state.blocksInteraction(player)) {
            player.sendContainerToPlayer(player.openContainer);
            ci.cancel();
        }
    }
}
