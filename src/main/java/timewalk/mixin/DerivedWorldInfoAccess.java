package timewalk.mixin;

import net.minecraft.world.storage.DerivedWorldInfo;
import net.minecraft.world.storage.WorldInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DerivedWorldInfo.class)
public interface DerivedWorldInfoAccess {
    @Accessor("delegate") WorldInfo timewalk$getDelegate();
}
