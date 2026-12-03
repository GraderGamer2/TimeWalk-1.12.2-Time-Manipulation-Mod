package timewalk.mixin;

import net.minecraft.entity.player.EntityPlayerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;

@Mixin(EntityPlayerMP.class)
abstract class EntityPlayerMPMixin {
    @Inject(method = {"onUpdate", "onUpdateEntity"}, at = @At("HEAD"), cancellable = true)
    private void timewalk$playerStep(CallbackInfo ci) {
        EntityPlayerMP player = (EntityPlayerMP) (Object) this;
        var state = TimeWalk.state(player.getServer());
        if (state != null && !state.canSimulate(player)) {
            ci.cancel();
        }
    }
}
