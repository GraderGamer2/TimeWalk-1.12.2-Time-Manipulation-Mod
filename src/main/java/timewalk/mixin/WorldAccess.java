package timewalk.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(World.class)
public interface WorldAccess {
    @Accessor List<Entity> getWeatherEffects();
    @Accessor int getUpdateLCG();
    @Accessor void setUpdateLCG(int value);
    @Accessor float getPrevRainingStrength();
    @Accessor void setPrevRainingStrength(float value);
    @Accessor float getRainingStrength();
    @Accessor void setRainingStrength(float value);
    @Accessor float getPrevThunderingStrength();
    @Accessor void setPrevThunderingStrength(float value);
    @Accessor float getThunderingStrength();
    @Accessor void setThunderingStrength(float value);
}
