package timewalk.rewind;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.NonNullList;
import timewalk.mixin.ItemStackAccess;

/** Private destination for a recorder request. Normal world saves never use this path. */
public final class ChestSnapshot extends NBTTagCompound {
    private final NBTTagList previous;

    ChestSnapshot(NBTTagCompound data) {
        previous = data.getTagList("Items", 10);
    }

    /** Check every slot, including in-place count changes and newly emptied slots. */
    public boolean reuseItems(NonNullList<ItemStack> stacks) {
        int index = 0;
        for (int slot = 0; slot < stacks.size(); slot++) {
            ItemStack stack = stacks.get(slot);
            if (stack.isEmpty()) {
                continue;
            }
            if (index >= previous.tagCount() || stack.hasTagCompound()) {
                return false;
            }
            ItemStackAccess access = (ItemStackAccess) (Object) stack;
            if (access.timewalk$capabilities() != null || access.timewalk$pendingCapabilities() != null) {
                return false;
            }
            var saved = previous.getCompoundTagAt(index++);
            var id = stack.getItem().getRegistryName();
            String name = saved.getString("id");
            if (id == null || !"minecraft".equals(id.getNamespace()) || saved.getSize() != 4
                || saved.getByte("Slot") != slot || saved.getByte("Count") != stack.getCount()
                || saved.getShort("Damage") != access.timewalk$rawDamage() || !name.startsWith("minecraft:")
                || name.length() != 10 + id.getPath().length() || !name.endsWith(id.getPath())) {
                return false;
            }
        }
        if (index != previous.tagCount()) {
            return false;
        }
        setTag("Items", previous);
        return true;
    }
}
