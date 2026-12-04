package timewalk.mixin;

import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityLivingBase.class)
public interface EntityLivingBaseAccess {
    @Accessor("dead") boolean timewalk$hasHandledDeath();
    @Accessor("dead") void timewalk$setHandledDeath(boolean dead);
}
