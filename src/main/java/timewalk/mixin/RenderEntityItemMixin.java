package timewalk.mixin;

import net.minecraft.client.renderer.entity.RenderEntityItem;
import net.minecraft.entity.item.EntityItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import timewalk.client.ClientTimeline;

@Mixin(RenderEntityItem.class)
abstract class RenderEntityItemMixin {
    @ModifyVariable(method = "doRender(Lnet/minecraft/entity/item/EntityItem;DDDFF)V", at = @At("HEAD"),
        argsOnly = true, ordinal = 1)
    private float timewalk$reverseItemAnimation(float partialTicks, EntityItem item) {
        return ClientTimeline.hasRewindPose(item) ? 1.0F - partialTicks : partialTicks;
    }
}
