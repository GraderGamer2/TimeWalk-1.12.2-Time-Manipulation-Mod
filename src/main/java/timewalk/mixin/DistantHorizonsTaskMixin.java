package timewalk.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import timewalk.TimeWalk;

@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.util.threading.ServerThreadTaskHandler", remap = false)
abstract class DistantHorizonsTaskMixin {
    @Inject(method = "runTasks", at = @At(value = "INVOKE", remap = false,
        target = "Lcom/seibel/distanthorizons/common/util/threading/ServerThreadTaskHandler;deferrableTasksCanRun()Z"),
        cancellable = true, remap = false, require = 0)
    private void timewalk$delayDistantGeneration(CallbackInfo ci) {
        if (TimeWalk.isRewindingOnServerThread()) {
            ci.cancel();
        }
    }
}
