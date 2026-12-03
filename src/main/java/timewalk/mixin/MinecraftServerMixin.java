package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import timewalk.TimeWalk;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    @WrapWithCondition(method = "updateTimeLightAndEntities", at = @At(value = "INVOKE",
        target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onPreWorldTick(Lnet/minecraft/world/World;)V", remap = false))
    private boolean timewalk$beforeWorldStep(FMLCommonHandler handler, World world) {
        var state = TimeWalk.state((MinecraftServer) (Object) this);
        return state == null || state.worldStep();
    }

    @WrapOperation(method = "updateTimeLightAndEntities", at = @At(value = "INVOKE",
        target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onPostWorldTick(Lnet/minecraft/world/World;)V", remap = false))
    private void timewalk$afterWorldStep(FMLCommonHandler handler, World world, Operation<Void> original) {
        var state = TimeWalk.state((MinecraftServer) (Object) this);
        if (state == null || state.worldStep()) {
            original.call(handler, world);
            if (state != null && world instanceof WorldServer serverWorld) {
                state.runExtraWorldStep(serverWorld, handler);
            }
        }
    }
}
