package timewalk.mixin;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ItemStack.class)
public interface ItemStackAccess {
    @Accessor("itemDamage") int timewalk$rawDamage();
    @Accessor(value = "capabilities", remap = false) CapabilityDispatcher timewalk$capabilities();
    @Accessor(value = "capNBT", remap = false) NBTTagCompound timewalk$pendingCapabilities();
}
