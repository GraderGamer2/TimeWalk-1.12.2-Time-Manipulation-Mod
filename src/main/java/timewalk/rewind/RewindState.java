package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.BlockEventData;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLongArray;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.network.play.server.SPacketChangeGameState;
import net.minecraft.network.play.server.SPacketPlayerPosLook;
import net.minecraft.network.play.server.SPacketSetExperience;
import net.minecraft.potion.PotionEffect;
import net.minecraft.network.play.server.SPacketTimeUpdate;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.storage.WorldInfo;
import timewalk.mixin.DerivedWorldInfoAccess;
import timewalk.mixin.EntityFireAccess;
import timewalk.mixin.EntityLivingBaseAccess;
import timewalk.mixin.NbtLongArrayAccess;
import timewalk.mixin.WorldAccess;
import timewalk.mixin.WorldServerAccess;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;

final class RewindState {
    private static final int BURNING_FLAG = 0;
    static final String MODDED_BLOCK = "timewalk.history.modded_block";
    static final String MOUNT = "timewalk.history.mount";
    static final int MAX_ENTITIES = 2048;
    private static final int MAX_TILES = 4096;
    private static final int MAX_SCHEDULED = 16_384;

    private RewindState() {}

    static boolean isVanilla(ResourceLocation id) {
        return id != null && "minecraft".equals(id.getNamespace());
    }

    static boolean records(Entity entity) {
        return !(entity instanceof EntityPlayerMP) && !entity.isDead;
    }

    static Chunk loadedChunk(WorldServer world, long key) {
        // The provider's getLoadedChunk clears the pending unload flag.
        Chunk chunk = world.getChunkProvider().loadedChunks.get(key);
        return chunk != null && chunk.isLoaded() ? chunk : null;
    }

    static long chunkKey(BlockPos pos) {
        return ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
    }

    static long updateChunk(WorldServer world, DeferredUpdate update) {
        if (update instanceof DeferredUpdate.Neighbor neighbor) {
            return chunkKey(neighbor.position());
        }
        Entity target = world.getEntityFromUuid(((DeferredUpdate.Attack) update).target());
        return target == null ? Long.MIN_VALUE : chunkKey(target.getPosition());
    }

    static StateTag entityTag(Entity entity) {
        ResourceLocation id = EntityList.getKey(entity);
        if (!isVanilla(id)) {
            throw new Boundary("timewalk.history.modded_entity");
        }
        NBTTagCompound nbt = entity.writeToNBT(new NBTTagCompound());
        // Each loaded entity is recorded separately. Keep riding links for validation.
        nbt.removeTag("Passengers");
        nbt.setString("id", id.toString());
        nbt.setInteger("TimeWalkTicks", entity.ticksExisted);
        nbt.setBoolean("TimeWalkBurning", ((EntityFireAccess) entity).timewalk$getFlag(BURNING_FLAG));
        if (entity instanceof EntityLivingBase living) {
            nbt.setBoolean("TimeWalkHandledDeath", ((EntityLivingBaseAccess) living).timewalk$hasHandledDeath());
        }
        return new StateTag(nbt, Mounts.capture(entity));
    }

    static void restoreBurningFlag(Entity entity, NBTTagCompound data) {
        ((EntityFireAccess) entity).timewalk$setFlag(BURNING_FLAG, data.getBoolean("TimeWalkBurning"));
    }

    static StateTag tileTag(TileEntity tile) {
        if (!isVanilla(TileEntity.getKey(tile.getClass()))) {
            throw new Boundary("timewalk.history.modded_tile");
        }
        return new StateTag(tile.writeToNBT(new NBTTagCompound()));
    }

    record Mounts(UUID vehicle, List<UUID> passengers) {
        private static final Mounts EMPTY = new Mounts(null, List.of());

        static Mounts capture(Entity entity) {
            Entity vehicle = entity.getRidingEntity();
            if (vehicle == null && !entity.isBeingRidden()) {
                return EMPTY;
            }
            return new Mounts(vehicle == null ? null : vehicle.getUniqueID(),
                entity.getPassengers().stream().map(Entity::getUniqueID).toList());
        }

        boolean mounted() {
            return vehicle != null || !passengers.isEmpty();
        }

        boolean complete(Map<UUID, StateTag> entities) {
            return (vehicle == null || entities.containsKey(vehicle))
                && (passengers.isEmpty() || passengers.stream().allMatch(entities::containsKey));
        }
    }

    record StateTag(NBTTagCompound data, Mounts mounts, long weight) {
        StateTag(NBTTagCompound data) {
            this(data, Mounts.EMPTY);
        }

        StateTag(NBTTagCompound data, Mounts mounts) {
            this(data, mounts, weightOf(data, 0) + (mounts.mounted() ? 64L + 24L * mounts.passengers().size() : 0));
        }
    }

    record Checkpoint(Map<WorldServer, WorldSnapshot> worlds, EntityPlayerMP player, StateTag playerTag) {
        static Checkpoint capture(TemporalServer state, EntityPlayerMP player, LongPredicate visible, Budget budget) {
            WorldServer world = player.getServerWorld();
            WorldSnapshot snapshot = WorldSnapshot.capture(state, world, visible, budget);
            StateTag playerTag = PlayerSnapshot.capture(player);
            budget.retain(playerTag.weight());
            return new Checkpoint(Map.of(world, snapshot), player, playerTag);
        }
    }

    record WorldSnapshot(Clock clock, Map<UUID, StateTag> entities, Set<UUID> loadedEntities,
                         Long2ObjectOpenHashMap<StateTag> tiles,
                         List<NextTickListEntry> scheduled, List<BlockEventData> blockEvents,
                         List<DeferredUpdate> deferred) {
        static WorldSnapshot capture(TemporalServer state, WorldServer world, LongPredicate visible, Budget budget) {
            if (((WorldAccess) world).getWeatherEffects().stream().anyMatch(entity -> visible.test(chunkKey(entity.getPosition())))) {
                throw new Boundary("timewalk.history.unsupported");
            }
            Map<UUID, StateTag> entities = new LinkedHashMap<>();
            Set<UUID> loadedEntities = new HashSet<>();
            for (Entity entity : world.loadedEntityList) {
                if (!records(entity)) {
                    continue;
                }
                if (loadedEntities.add(entity.getUniqueID())) {
                    budget.retain(48);
                }
                if (!visible.test(ChunkPos.asLong(MathHelper.floor(entity.posX) >> 4, MathHelper.floor(entity.posZ) >> 4))) {
                    continue;
                }
                if (entities.size() >= MAX_ENTITIES) {
                    throw new Boundary("timewalk.history.budget");
                }
                StateTag tag = entityTag(entity);
                budget.retain(tag.weight());
                entities.put(entity.getUniqueID(), tag);
            }
            for (StateTag tag : entities.values()) {
                if (!tag.mounts().complete(entities)) {
                    throw new Boundary(MOUNT);
                }
            }
            Long2ObjectOpenHashMap<StateTag> tiles = new Long2ObjectOpenHashMap<>();
            for (TileEntity tile : world.loadedTileEntityList) {
                var pos = tile.getPos();
                if (tile.isInvalid() || !visible.test(chunkKey(pos))) {
                    continue;
                }
                if (tiles.size() >= MAX_TILES) {
                    throw new Boundary("timewalk.history.budget");
                }
                StateTag tag = tileTag(tile);
                budget.retain(tag.weight());
                tiles.put(pos.toLong(), tag);
            }
            List<BlockEventData> blockEvents = new ArrayList<>(BlockEvents.copy(world).stream()
                .filter(event -> visible.test(chunkKey(event.getPosition()))).toList());
            List<DeferredUpdate> deferred = new ArrayList<>(state.deferred(world).stream()
                .filter(update -> visible.test(updateChunk(world, update))).toList());
            if (blockEvents.size() > MAX_SCHEDULED) {
                throw new Boundary("timewalk.history.budget");
            }
            if (blockEvents.stream().anyMatch(event -> !isVanilla(event.getBlock().getRegistryName()))) {
                throw new Boundary(MODDED_BLOCK);
            }
            List<NextTickListEntry> scheduled = new ArrayList<>();
            for (NextTickListEntry tick : ((WorldServerAccess) world).getPendingTickListEntriesTreeSet()) {
                if (!visible.test(chunkKey(tick.position))) {
                    continue;
                }
                if (!isVanilla(tick.getBlock().getRegistryName())) {
                    throw new Boundary(MODDED_BLOCK);
                }
                if (scheduled.size() >= MAX_SCHEDULED) {
                    throw new Boundary("timewalk.history.budget");
                }
                scheduled.add(tick);
            }
            for (DeferredUpdate update : deferred) {
                if (update instanceof DeferredUpdate.Attack) {
                    throw new Boundary("timewalk.history.unsupported");
                }
                if (update instanceof DeferredUpdate.Neighbor neighbor && !isVanilla(neighbor.block().getRegistryName())) {
                    throw new Boundary(MODDED_BLOCK);
                }
            }
            budget.retain(128 + 64L * (scheduled.size() + blockEvents.size() + deferred.size()));
            return new WorldSnapshot(Clock.capture(world), entities, loadedEntities, tiles, scheduled, blockEvents, deferred);
        }
    }

    static final class PlayerSnapshot {
        private PlayerSnapshot() {}

        static StateTag capture(EntityPlayerMP player) {
            if (!player.isEntityAlive() || player.isRiding() || player.isBeingRidden() || player.isPlayerSleeping()) {
                throw new Boundary(MOUNT);
            }
            // A chest's durable inventory is recorded with its tile. Workbench output and arbitrary
            // open containers can carry transient slots whose owners are not part of that snapshot.
            if ((player.openContainer != player.inventoryContainer && !(player.openContainer instanceof ContainerChest))
                || hasCraftingInputs(player)) {
                throw new Boundary("timewalk.history.container");
            }
            NBTTagCompound tag = new NBTTagCompound();
            tag.setTag("inventory", player.inventory.writeToNBT(new NBTTagList()));
            tag.setTag("ender", player.getInventoryEnderChest().saveInventoryToNBT());
            tag.setTag("cursor", player.inventory.getItemStack().writeToNBT(new NBTTagCompound()));
            tag.setTag("effects", potionEffects(player));
            tag.setFloat("health", player.getHealth());
            tag.setFloat("absorption", player.getAbsorptionAmount());
            tag.setInteger("air", player.getAir());
            var fire = (EntityFireAccess) player;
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
            return new StateTag(tag);
        }

        static boolean hasCraftingInputs(EntityPlayerMP player) {
            var grid = ((net.minecraft.inventory.ContainerPlayer) player.inventoryContainer).craftMatrix;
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
                player.inventory.readFromNBT(tag.getTagList("inventory", 10));
            }
            if (!tag.getTag("ender").equals(current.getTag("ender"))) {
                player.getInventoryEnderChest().loadInventoryFromNBT(tag.getTagList("ender", 10));
            }
            if (cursorChanged) {
                player.inventory.setItemStack(new ItemStack(tag.getCompoundTag("cursor")));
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
            player.setHealth(tag.getFloat("health"));
            player.setAbsorptionAmount(tag.getFloat("absorption"));
            player.setAir(tag.getInteger("air"));
            ((EntityFireAccess) player).timewalk$setFireTicks(tag.getInteger("fire"));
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

        private static NBTTagList potionEffects(EntityPlayerMP player) {
            NBTTagList effects = new NBTTagList();
            for (PotionEffect effect : player.getActivePotionEffects()) {
                effects.appendTag(effect.writeCustomPotionEffectToNBT(new NBTTagCompound()));
            }
            return effects;
        }
    }

    record Destination(double x, double y, double z) {
        BlockPos block() {
            return new BlockPos(x, y, z);
        }
    }

    record Clock(long total, long time, int clear, int rain, int thunder, boolean raining, boolean thundering,
                 int lcg, float rainStrength, float oldRain, float thunderStrength, float oldThunder) {
        static Clock capture(WorldServer world) {
            WorldInfo info = savedInfo(world);
            WorldAccess fields = (WorldAccess) world;
            return new Clock(world.getTotalWorldTime(), world.getWorldTime(), info.getCleanWeatherTime(),
                info.getRainTime(), info.getThunderTime(), info.isRaining(), info.isThundering(),
                fields.getUpdateLCG(), fields.getRainingStrength(), fields.getPrevRainingStrength(),
                fields.getThunderingStrength(), fields.getPrevThunderingStrength());
        }

        void apply(WorldServer world) {
            WorldInfo info = savedInfo(world);
            info.setWorldTotalTime(total);
            if (info == world.getWorldInfo()) {
                world.setWorldTime(time);
            } else {
                info.setWorldTime(time);
            }
            info.setCleanWeatherTime(clear);
            info.setRainTime(rain);
            info.setThunderTime(thunder);
            info.setRaining(raining);
            info.setThundering(thundering);
            WorldAccess fields = (WorldAccess) world;
            fields.setUpdateLCG(lcg);
            fields.setRainingStrength(rainStrength);
            fields.setPrevRainingStrength(oldRain);
            fields.setThunderingStrength(thunderStrength);
            fields.setPrevThunderingStrength(oldThunder);
            world.setSkylightSubtracted(world.calculateSkylightSubtracted(1.0F));
            int dimension = world.provider.getDimension();
            var players = world.getMinecraftServer().getPlayerList();
            players.sendPacketToAllPlayersInDimension(new SPacketTimeUpdate(total, time,
                world.getGameRules().getBoolean("doDaylightCycle")), dimension);
            players.sendPacketToAllPlayersInDimension(new SPacketChangeGameState(7, rainStrength), dimension);
            players.sendPacketToAllPlayersInDimension(new SPacketChangeGameState(8, thunderStrength), dimension);
        }

        private static WorldInfo savedInfo(WorldServer world) {
            WorldInfo info = world.getWorldInfo();
            // Vanilla secondary dimensions read the saved clock through a read-only delegate.
            while (info instanceof DerivedWorldInfoAccess derived) {
                info = derived.timewalk$getDelegate();
            }
            return info;
        }
    }

    record ScheduledDelta(List<NextTickListEntry> removed, List<NextTickListEntry> added) {
        static ScheduledDelta between(List<NextTickListEntry> before, List<NextTickListEntry> after,
                                      Set<NextTickListEntry> initialTicks) {
            if (before.size() == after.size()) {
                int index = 0;
                while (index < before.size() && before.get(index) == after.get(index)) {
                    index++;
                }
                if (index == before.size()) {
                    return new ScheduledDelta(List.of(), List.of());
                }
            }
            List<NextTickListEntry> added = absentFrom(after, before);
            added.removeIf(initialTicks::contains);
            return new ScheduledDelta(absentFrom(before, after), added);
        }

        private static List<NextTickListEntry> absentFrom(List<NextTickListEntry> source, List<NextTickListEntry> other) {
            Map<NextTickListEntry, Boolean> present = new IdentityHashMap<>();
            for (NextTickListEntry tick : other) {
                present.put(tick, Boolean.TRUE);
            }
            List<NextTickListEntry> difference = new ArrayList<>();
            for (NextTickListEntry tick : source) {
                if (!present.containsKey(tick)) {
                    difference.add(tick);
                }
            }
            return difference;
        }

        void apply(WorldServer world, boolean reverse) {
            var fields = (WorldServerAccess) world;
            var ordered = fields.getPendingTickListEntriesTreeSet();
            var indexed = fields.getPendingTickListEntriesHashSet();
            for (var entry : reverse ? added : removed) {
                ordered.remove(entry);
                indexed.remove(entry);
            }
            for (var entry : reverse ? removed : added) {
                ordered.add(entry);
                indexed.add(entry);
            }
        }

        boolean matchesAfter(WorldServer world) {
            var fields = (WorldServerAccess) world;
            var pending = fields.getPendingTickListEntriesTreeSet();
            var indexed = fields.getPendingTickListEntriesHashSet();
            for (NextTickListEntry tick : added) {
                if (!pending.contains(tick) || !indexed.contains(tick)) {
                    return false;
                }
            }
            Set<NextTickListEntry> replaced = added.isEmpty() || removed.isEmpty() ? Set.of() : new HashSet<>(added);
            for (NextTickListEntry tick : removed) {
                if (pending.contains(tick) || indexed.contains(tick) && !replaced.contains(tick)) {
                    return false;
                }
            }
            return true;
        }

        long weight() {
            return 128 + 96L * (removed.size() + added.size());
        }
    }

    static final class Budget {
        private final long limit;
        private long used;

        Budget(long limit) {
            this.limit = limit;
        }

        void retain(long bytes) {
            if (bytes > limit - used) {
                throw new Boundary("timewalk.history.budget");
            }
            used += bytes;
        }
    }

    static final class Boundary extends RuntimeException {
        final String key;

        Boundary(String key) {
            super(null, null, false, false);
            this.key = key;
        }
    }

    private static long weightOf(NBTBase tag, int depth) {
        if (depth >= 48) {
            throw new Boundary("timewalk.history.budget");
        }
        if (tag instanceof NBTTagCompound compound) {
            long count = 160;
            for (String key : compound.getKeySet()) {
                count += 144L + 2L * key.length() + weightOf(compound.getTag(key), depth + 1);
            }
            return count;
        }
        if (tag instanceof NBTTagList list) {
            long count = 112;
            for (int i = 0; i < list.tagCount(); i++) {
                count += 16 + weightOf(list.get(i), depth + 1);
            }
            return count;
        }
        return 80 + switch (tag) {
            case NBTTagByteArray array -> array.getByteArray().length;
            case NBTTagIntArray array -> 4L * array.getIntArray().length;
            case NBTTagLongArray array -> 8L * ((NbtLongArrayAccess) array).timewalk$getData().length;
            case NBTTagString string -> 2L * string.getString().length();
            default -> 0;
        };
    }
}
