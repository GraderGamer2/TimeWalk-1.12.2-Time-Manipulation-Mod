package timewalk.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.NonNullList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import timewalk.rewind.ChestSnapshot;

@Mixin(TileEntityChest.class)
abstract class ChestSnapshotMixin {
    // A storage mod may replace this call. In that case use its normal serializer.
    @WrapOperation(method = "writeToNBT", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/inventory/ItemStackHelper;saveAllItems(Lnet/minecraft/nbt/NBTTagCompound;Lnet/minecraft/util/NonNullList;)Lnet/minecraft/nbt/NBTTagCompound;"))
    private NBTTagCompound timewalk$saveChest(NBTTagCompound tag, NonNullList<ItemStack> items,
                                              Operation<NBTTagCompound> original) {
        return tag instanceof ChestSnapshot snapshot && snapshot.reuseItems(items)
            ? tag : original.call(tag, items);
    }
}
