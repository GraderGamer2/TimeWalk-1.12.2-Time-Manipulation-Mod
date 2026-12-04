package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import timewalk.client.ClientTimeline;

@Mixin(NetHandlerPlayClient.class)
abstract class NetHandlerPlayClientMixin {
    @WrapWithCondition(method = {"handleEntityMovement", "handleEntityTeleport"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/entity/Entity;setPositionAndRotationDirect(DDDFFIZ)V"))
    private boolean timewalk$keepRewindPose(Entity entity, double x, double y, double z, float yaw, float pitch,
                                            int steps, boolean teleport) {
        // Let vanilla update its relative-packet coordinates while rendering the rewind pose.
        return !ClientTimeline.hasRewindPose(entity);
    }

    @WrapOperation(method = "handlePlayerPosLook", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/entity/player/EntityPlayer;setPositionAndRotation(DDDFF)V"))
    private void timewalk$rewindPlayerCamera(EntityPlayer player, double x, double y, double z, float yaw, float pitch,
                                             Operation<Void> original) {
        if (!ClientTimeline.rewinding() || ClientTimeline.exempt(player)) {
            original.call(player, x, y, z, yaw, pitch);
            return;
        }
        double oldX = player.posX;
        double oldY = player.posY;
        double oldZ = player.posZ;
        float oldYaw = player.rotationYaw;
        float oldPitch = player.rotationPitch;
        original.call(player, x, y, z, yaw, pitch);
        player.prevPosX = player.lastTickPosX = oldX;
        player.prevPosY = player.lastTickPosY = oldY;
        player.prevPosZ = player.lastTickPosZ = oldZ;
        player.prevRotationYaw = oldYaw;
        player.prevRotationPitch = oldPitch;
        ClientTimeline.notePose(player);
    }
}
