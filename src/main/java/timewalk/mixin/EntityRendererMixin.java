package timewalk.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import timewalk.client.ClientTimeline;

@Mixin(EntityRenderer.class)
abstract class EntityRendererMixin {
    @ModifyVariable(method = "renderWorldPass", at = @At("HEAD"), argsOnly = true)
    private float timewalk$rewindView(float partialTicks) {
        Entity camera = Minecraft.getMinecraft().getRenderViewEntity();
        return ClientTimeline.hasRewindPose(camera) ? ClientTimeline.entityPartialTick(camera, partialTicks) : partialTicks;
    }
}
