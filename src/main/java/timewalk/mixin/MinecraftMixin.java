package timewalk.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.particle.ParticleManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.client.ClientTimeline;
import timewalk.item.TemporalWatch;
import timewalk.item.WatchAction;
import timewalk.net.TemporalNetwork;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    // The later invocation in processKeyBinds repeats for a held use control.
    @WrapOperation(method = "processKeyBinds", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/Minecraft;rightClickMouse()V", ordinal = 0))
    private void timewalk$useWatchOnPress(Minecraft game, Operation<Void> original) {
        var player = game.player;
        if (game.currentScreen != null || player == null || player.isSpectator()
            || !TemporalWatch.isReadyToUse(player) || game.getConnection() == null) {
            original.call(game);
            return;
        }
        WatchAction action;
        if (GuiScreen.isCtrlKeyDown()) {
            action = WatchAction.CHANGE_MULTIPLIER;
        } else if (GuiScreen.isShiftKeyDown()) {
            action = WatchAction.SELECT_ABILITY;
        } else {
            action = WatchAction.ACTIVATE;
        }
        ((PlayerControllerAccess) game.playerController).timewalk$syncCurrentPlayItem();
        TemporalNetwork.CHANNEL.sendToServer(new TemporalNetwork.Control(action));
    }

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

    @Inject(method = "rightClickMouse", at = @At("HEAD"), cancellable = true)
    private void timewalk$gateBaseUse(CallbackInfo ci) {
        var player = ((Minecraft) (Object) this).player;
        if (player != null && (ClientTimeline.blocksInteraction(player)
            || (!player.isSpectator() && TemporalWatch.isReadyToUse(player)))) {
            ci.cancel();
        }
    }

    @Inject(method = {"clickMouse", "middleClickMouse", "sendClickBlockToController"},
        at = @At("HEAD"), cancellable = true)
    private void timewalk$gateClicks(CallbackInfo ci) {
        var player = ((Minecraft) (Object) this).player;
        if (player != null && ClientTimeline.blocksInteraction(player)) {
            ci.cancel();
        }
    }
}
