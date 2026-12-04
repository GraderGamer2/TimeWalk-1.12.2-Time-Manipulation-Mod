package timewalk.mixin;

import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface EntityFireAccess {
    @Accessor("fire") int timewalk$getFireTicks();
    @Accessor("fire") void timewalk$setFireTicks(int ticks);
    @Invoker("getFlag") boolean timewalk$getFlag(int flag);
    @Invoker("setFlag") void timewalk$setFlag(int flag, boolean value);
}
