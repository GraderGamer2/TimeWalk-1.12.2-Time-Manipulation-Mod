package timewalk.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.FMLCommonHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import timewalk.TimeWalk;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    @WrapWithCondition(method = "updateTimeLightAndEntities", at = {
        @At(value = "INVOKE", target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onPreWorldTick(Lnet/minecraft/world/World;)V", remap = false),
        @At(value = "INVOKE", target = "Lnet/minecraftforge/fml/common/FMLCommonHandler;onPostWorldTick(Lnet/minecraft/world/World;)V", remap = false)
    })
    private boolean timewalk$worldTickEvents(FMLCommonHandler handler, World world) {
        var state = TimeWalk.state((MinecraftServer) (Object) this);
        return state == null || state.worldStep();
    }
}
