package timewalk.mixin;

import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import timewalk.client.ClientTimeline;

@Mixin(RenderManager.class)
abstract class RenderManagerMixin {
    @ModifyVariable(method = "renderEntityStatic", at = @At("HEAD"), argsOnly = true)
    private float timewalk$entityPartial(float partialTicks, Entity entity) {
        return ClientTimeline.entityPartialTick(entity, partialTicks);
    }
}
