package timewalk.mixin;

import net.minecraft.entity.Entity;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface EntityStateAccess {
    @Accessor(value = "capabilities", remap = false) CapabilityDispatcher timewalk$capabilities();
    @Accessor("fire") int timewalk$getFireTicks();
    @Accessor("fire") void timewalk$setFireTicks(int ticks);
    @Invoker("getFlag") boolean timewalk$getFlag(int flag);
    @Invoker("setFlag") void timewalk$setFlag(int flag, boolean value);
}
