package timewalk.rewind;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.play.server.SPacketPlayerPosLook;
import net.minecraft.network.play.server.SPacketSetExperience;
import net.minecraft.potion.PotionEffect;
import timewalk.mixin.EntityStateAccess;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Destination;
import timewalk.rewind.RewindState.StateTag;

import java.util.EnumSet;
import java.util.Set;

import static timewalk.rewind.RewindState.BURNING_FLAG;
import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.restoreBurningFlag;

/** Captures local player state without moving watch settings onto the timeline. */
final class PlayerSnapshot {
    private PlayerSnapshot() {}

    static StateTag capture(EntityPlayerMP player, StateTag previous) {
        if (!player.isEntityAlive() || player.isRiding() || player.isBeingRidden() || player.isPlayerSleeping()) {
            throw new Boundary(MOUNT);
        }
        // A chest's durable inventory is recorded with its tile. Workbench output and arbitrary
        // open containers can carry transient slots whose owners are not part of that snapshot.
        if ((player.openContainer != player.inventoryContainer && !isLocalChest(player))
            || hasCraftingInputs(player)) {
            throw new Boundary("timewalk.history.container");
        }
        NBTTagCompound tag = new NBTTagCompound();
        var research = player.getEntityData().getTag("universalcoins:research");
        if (research != null) {
            // A transaction marker only. Replaying a purchase also requires the account ledger.
            tag.setTag("research", research);
        }
        tag.setTag("inventory", player.inventory.writeToNBT(new NBTTagList()));
        tag.setTag("ender", player.getInventoryEnderChest().saveInventoryToNBT());
        tag.setTag("cursor", player.inventory.getItemStack().writeToNBT(new NBTTagCompound()));
        tag.setTag("effects", potionEffects(player));
        tag.setFloat("health", player.getHealth());
        tag.setFloat("absorption", player.getAbsorptionAmount());
        tag.setInteger("air", player.getAir());
        var fire = (EntityStateAccess) player;
        var capabilities = fire.timewalk$capabilities();
        if (capabilities != null) {
            tag.setTag("ForgeCaps", capabilities.serializeNBT());
        }
        tag.setInteger("fire", fire.timewalk$getFireTicks());
        tag.setBoolean("TimeWalkBurning", fire.timewalk$getFlag(BURNING_FLAG));
        tag.setFloat("xp", player.experience);
        tag.setInteger("xpLevel", player.experienceLevel);
        tag.setInteger("xpTotal", player.experienceTotal);
        player.getFoodStats().writeNBT(tag);
        tag.setDouble("x", player.posX);
        tag.setDouble("y", player.posY);
        tag.setDouble("z", player.posZ);
        tag.setFloat("yaw", player.rotationYaw);
        tag.setFloat("pitch", player.rotationPitch);
        tag.setDouble("mx", player.motionX);
        tag.setDouble("my", player.motionY);
        tag.setDouble("mz", player.motionZ);
        tag.setFloat("fall", player.fallDistance);
        tag.setBoolean("ground", player.onGround);
        return StateTag.player(tag, previous);
    }

    static boolean isLocalChest(EntityPlayerMP player) {
        if (player.openContainer == null || player.openContainer.getClass() != ContainerChest.class) {
            return false;
        }
        var inventory = ((ContainerChest) player.openContainer).getLowerChestInventory();
        return inventory instanceof net.minecraft.tileentity.TileEntityChest
            || inventory instanceof net.minecraft.inventory.InventoryLargeChest
            || inventory == player.getInventoryEnderChest();
    }

    static boolean hasCraftingInputs(EntityPlayerMP player) {
        if (!(player.inventoryContainer instanceof net.minecraft.inventory.ContainerPlayer container)) {
            return true;
        }
        var grid = container.craftMatrix;
        for (int i = 0; i < grid.getSizeInventory(); i++) {
            if (!grid.getStackInSlot(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    static void apply(EntityPlayerMP player, StateTag snapshot, StateTag previous, boolean immune, Destination destination) {
        var tag = snapshot.data();
        var current = previous == null ? new NBTTagCompound() : previous.data();
        boolean inventoryChanged = !tag.getTag("inventory").equals(current.getTag("inventory"));
        boolean cursorChanged = !tag.getTag("cursor").equals(current.getTag("cursor"));
        if (inventoryChanged) {
            player.inventory.readFromNBT(tag.getTagList("inventory", 10).copy());
            player.inventory.markDirty();
        }
        if (!tag.getTag("ender").equals(current.getTag("ender"))) {
            player.getInventoryEnderChest().loadInventoryFromNBT(tag.getTagList("ender", 10).copy());
        }
        if (cursorChanged) {
            player.inventory.setItemStack(new ItemStack(tag.getCompoundTag("cursor").copy()));
        }
        NBTTagList effects = tag.getTagList("effects", 10);
        if (!effects.equals(current.getTag("effects"))) {
            player.clearActivePotions();
            for (int index = 0; index < effects.tagCount(); index++) {
                PotionEffect effect = PotionEffect.readCustomPotionEffectFromNBT(effects.getCompoundTagAt(index));
                if (effect != null) {
                    player.addPotionEffect(effect);
                }
            }
        }
        restoreCapabilities(player, tag, current);
        player.setHealth(tag.getFloat("health"));
        player.setAbsorptionAmount(tag.getFloat("absorption"));
        player.setAir(tag.getInteger("air"));
        ((EntityStateAccess) player).timewalk$setFireTicks(tag.getInteger("fire"));
        restoreBurningFlag(player, tag);
        player.getFoodStats().readNBT(tag);
        boolean experienceChanged = previous == null || tag.getFloat("xp") != player.experience
            || tag.getInteger("xpLevel") != player.experienceLevel || tag.getInteger("xpTotal") != player.experienceTotal;
        if (experienceChanged) {
            player.experience = tag.getFloat("xp");
            player.experienceLevel = tag.getInteger("xpLevel");
            player.experienceTotal = tag.getInteger("xpTotal");
            player.connection.sendPacket(new SPacketSetExperience(player.experience, player.experienceTotal, player.experienceLevel));
        }
        if (!immune) {
            player.motionX = tag.getDouble("mx");
            player.motionY = tag.getDouble("my");
            player.motionZ = tag.getDouble("mz");
            player.fallDistance = tag.getFloat("fall");
            player.onGround = tag.getBoolean("ground");
        }
        float yaw = tag.getFloat("yaw");
        float pitch = tag.getFloat("pitch");
        boolean relocated = destination.x() != player.posX || destination.y() != player.posY || destination.z() != player.posZ;
        if (relocated || !immune && (yaw != player.rotationYaw || pitch != player.rotationPitch)) {
            if (immune) {
                player.connection.setPlayerLocation(destination.x(), destination.y(), destination.z(), 0, 0,
                    EnumSet.of(SPacketPlayerPosLook.EnumFlags.Y_ROT, SPacketPlayerPosLook.EnumFlags.X_ROT));
                player.fallDistance = 0;
            } else {
                player.connection.setPlayerLocation(destination.x(), destination.y(), destination.z(), yaw, pitch, Set.of());
            }
        }
        if (inventoryChanged || cursorChanged) {
            player.sendContainerToPlayer(player.inventoryContainer);
        }
    }

    private static void restoreCapabilities(EntityPlayerMP player, NBTTagCompound target, NBTTagCompound current) {
        var dispatcher = ((EntityStateAccess) player).timewalk$capabilities();
        if (dispatcher == null) {
            return;
        }
        var saved = target.getCompoundTag("ForgeCaps");
        var live = current.getCompoundTag("ForgeCaps");
        if (saved.equals(live)) {
            return;
        }
        // Forge visits only supplied keys. Leave unrelated providers alone.
        var changed = new NBTTagCompound();
        for (String key : saved.getKeySet()) {
            if (!saved.getTag(key).equals(live.getTag(key))) {
                changed.setTag(key, saved.getTag(key).copy());
            }
        }
        dispatcher.deserializeNBT(changed);
    }

    private static NBTTagList potionEffects(EntityPlayerMP player) {
        NBTTagList effects = new NBTTagList();
        for (PotionEffect effect : player.getActivePotionEffects()) {
            effects.appendTag(effect.writeCustomPotionEffectToNBT(new NBTTagCompound()));
        }
        return effects;
    }
}
