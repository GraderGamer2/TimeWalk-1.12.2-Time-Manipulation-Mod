package timewalk.mixin;

import net.minecraft.world.storage.WorldSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;

@Mixin(WorldSavedData.class)
abstract class WorldSavedDataMixin {
    @Inject(method = "setDirty", at = @At("HEAD"))
    private void timewalk$externalWrite(boolean dirty, CallbackInfo ci) {
        if (dirty) {
            TimeWalk.savedDataChanged(((WorldSavedData) (Object) this).mapName);
        }
    }
}
