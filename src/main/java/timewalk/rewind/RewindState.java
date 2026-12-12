package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.BlockEventData;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLongArray;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.network.play.server.SPacketChangeGameState;
import net.minecraft.network.play.server.SPacketTimeUpdate;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.storage.WorldInfo;
import timewalk.mixin.DerivedWorldInfoAccess;
import timewalk.mixin.EntityLivingBaseAccess;
import timewalk.mixin.EntityStateAccess;
import timewalk.mixin.NbtLongArrayAccess;
import timewalk.mixin.WorldAccess;
import timewalk.mixin.WorldServerAccess;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;

final class RewindState {
    static final int BURNING_FLAG = 0;
    static final String MODDED_BLOCK = "timewalk.history.modded_block";
    static final String MOUNT = "timewalk.history.mount";
    static final int MAX_ENTITIES = 2048;
    private static final int MAX_TILES = 4096;
    private static final int MAX_SCHEDULED = 16_384;

    static final String TOPOLOGY = "timewalk.history.topology";
    static final String CHUNK_CHANGED = "timewalk.history.chunk_changed";
    static final String CHUNK_UNLOADED = "timewalk.history.chunk_unloaded";

    private RewindState() {}

    static StateTag tileAt(WorldServer world, BlockPos pos) {
        Chunk chunk = RewindState.loadedChunk(world, chunkKey(pos));
        TileEntity tile = chunk == null ? null : chunk.getTileEntity(pos, Chunk.EnumCreateEntityType.CHECK);
        return tile == null || tile.isInvalid() ? null : RewindState.tileTag(tile);
    }

    static Chunk requireChunk(WorldServer world, long key) {
        Chunk chunk = RewindState.loadedChunk(world, key);
        if (chunk == null) {
            throw new Boundary(CHUNK_UNLOADED);
        }
        return chunk;
    }

    static BlockPos entityPosition(StateTag tag) {
        var pos = tag.data().getTagList("Pos", 6);
        if (pos.tagCount() != 3) {
            throw new Boundary("timewalk.history.unsupported");
        }
        return new BlockPos(pos.getDoubleAt(0), pos.getDoubleAt(1), pos.getDoubleAt(2));
    }

    static boolean registered(Block block) {
        ResourceLocation key = block.getRegistryName();
        return key != null && Block.REGISTRY.getObject(key) == block;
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
        return entityTag(entity, null);
    }

    private static StateTag entityTag(Entity entity, StateTag previous) {
        ResourceLocation id = EntityList.getKey(entity);
        if (id == null || EntityList.getClass(id) != entity.getClass()) {
            throw new Boundary("timewalk.history.modded_entity");
        }
        NBTTagCompound nbt = entity.writeToNBT(new NBTTagCompound());
        // Each loaded entity is recorded separately. Keep riding links for validation.
        if (!nbt.hasUniqueId("UUID") || !entity.getUniqueID().equals(nbt.getUniqueId("UUID"))
            || nbt.getTagList("Pos", 6).tagCount() != 3 || nbt.getTagList("Rotation", 5).tagCount() != 2) {
            throw new Boundary("timewalk.history.modded_entity");
        }
        nbt.removeTag("Passengers");
        nbt.setString("id", id.toString());
        nbt.setBoolean("TimeWalkBurning", ((EntityStateAccess) entity).timewalk$getFlag(BURNING_FLAG));
        if (entity instanceof EntityLivingBase living) {
            nbt.setBoolean("TimeWalkHandledDeath", ((EntityLivingBaseAccess) living).timewalk$hasHandledDeath());
        }
        return StateTag.capture(nbt, Mounts.capture(entity), entity.ticksExisted, previous);
    }

    static void restoreBurningFlag(Entity entity, NBTTagCompound data) {
        ((EntityStateAccess) entity).timewalk$setFlag(BURNING_FLAG, data.getBoolean("TimeWalkBurning"));
    }

    static StateTag tileTag(TileEntity tile) {
        return tileTag(tile, null);
    }

    private static StateTag tileTag(TileEntity tile, StateTag previous) {
        var key = TileEntity.getKey(tile.getClass());
        if (key == null) {
            throw new Boundary("timewalk.history.modded_tile");
        }
        var data = tile.writeToNBT(previous != null && tile.getClass() == TileEntityChest.class
            ? new ChestSnapshot(previous.data()) : new NBTTagCompound());
        BlockPos pos = tile.getPos();
        if (!key.toString().equals(data.getString("id")) || !data.hasKey("x", 3)
            || !data.hasKey("y", 3) || !data.hasKey("z", 3) || pos.getX() != data.getInteger("x")
            || pos.getY() != data.getInteger("y") || pos.getZ() != data.getInteger("z")) {
            throw new Boundary("timewalk.history.modded_tile");
        }
        return StateTag.capture(data, Mounts.EMPTY, 0, previous);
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

    /** Only detached trees may be shared. Entity age changes even when all saved data is stable. */
    record StateTag(NBTTagCompound data, Mounts mounts, long weight, int ticks) {
        static StateTag player(NBTTagCompound data, StateTag previous) {
            return capture(data, Mounts.EMPTY, 0, previous);
        }

        static StateTag capture(NBTTagCompound data, Mounts mounts, int ticks, StateTag previous) {
            if (previous != null && previous.mounts.equals(mounts) && data.equals(previous.data)) {
                return ticks == previous.ticks ? previous : new StateTag(previous.data, mounts, previous.weight, ticks);
            }
            // Item tags, ForgeData and capability writers can point into the live world.
            // Check the depth before copying, then keep the copy private to the recorder.
            long size = weightOf(data, 0) + (mounts.mounted() ? 64L + 24L * mounts.passengers().size() : 0);
            return new StateTag(data.copy(), mounts, size, ticks);
        }
    }

    record Checkpoint(WorldServer world, WorldSnapshot snapshot, EntityPlayerMP player, StateTag playerTag) {
        static Checkpoint capture(TemporalServer state, EntityPlayerMP player, LongPredicate visible,
                                  Budget budget, Checkpoint previous) {
            WorldServer world = player.getServerWorld();
            WorldSnapshot snapshot = WorldSnapshot.capture(state, world, visible, budget,
                previous == null || previous.world() != world ? null : previous.snapshot());
            StateTag playerTag = PlayerSnapshot.capture(player,
                previous != null && previous.player() == player ? previous.playerTag() : null);
            budget.retain(playerTag.weight());
            return new Checkpoint(world, snapshot, player, playerTag);
        }
    }

    record WorldSnapshot(Clock clock, Map<UUID, StateTag> entities, Set<UUID> loadedEntities,
                         Long2ObjectOpenHashMap<StateTag> tiles,
                         List<NextTickListEntry> scheduled, SnapshotQueue<BlockEventData> blockEvents,
                         SnapshotQueue<DeferredUpdate> deferred) {
        static WorldSnapshot capture(TemporalServer state, WorldServer world, LongPredicate visible, Budget budget,
                                     WorldSnapshot previous) {
            if (((WorldAccess) world).getWeatherEffects().stream().anyMatch(entity -> visible.test(chunkKey(entity.getPosition())))) {
                throw new Boundary("timewalk.history.unsupported");
            }
            Map<UUID, StateTag> entities = LinkedHashMap.newLinkedHashMap(previous == null ? 16 : previous.entities().size());
            Set<UUID> loadedEntities = HashSet.newHashSet(world.loadedEntityList.size());
            for (Entity entity : world.loadedEntityList) {
                if (!records(entity)) {
                    continue;
                }
                if (!loadedEntities.add(entity.getUniqueID())) {
                    throw new Boundary("timewalk.history.state_changed");
                }
                budget.retain(48);
                if (!visible.test(ChunkPos.asLong(MathHelper.floor(entity.posX) >> 4, MathHelper.floor(entity.posZ) >> 4))) {
                    continue;
                }
                if (entities.size() >= MAX_ENTITIES) {
                    throw new Boundary("timewalk.history.budget");
                }
                StateTag tag = entityTag(entity, previous == null ? null : previous.entities().get(entity.getUniqueID()));
                budget.retain(tag.weight());
                entities.put(entity.getUniqueID(), tag);
            }
            for (StateTag tag : entities.values()) {
                if (!tag.mounts().complete(entities)) {
                    throw new Boundary(MOUNT);
                }
            }
            Long2ObjectOpenHashMap<StateTag> tiles = new Long2ObjectOpenHashMap<>(previous == null ? 16 : previous.tiles().size());
            for (TileEntity tile : world.loadedTileEntityList) {
                var pos = tile.getPos();
                if (tile.isInvalid() || !visible.test(chunkKey(pos))) {
                    continue;
                }
                if (tiles.size() >= MAX_TILES) {
                    throw new Boundary("timewalk.history.budget");
                }
                StateTag tag = tileTag(tile, previous == null ? null : previous.tiles().get(pos.toLong()));
                budget.retain(tag.weight());
                if (tiles.put(pos.toLong(), tag) != null) {
                    throw new Boundary("timewalk.history.state_changed");
                }
            }
            var events = BlockEvents.copy(world);
            var blockEvents = new SnapshotQueue<BlockEventData>(Math.min(MAX_SCHEDULED, events.size()));
            for (var event : events) {
                if (visible.test(chunkKey(event.getPosition()))) {
                    checkUpdate(event.getBlock(), blockEvents.size());
                    blockEvents.add(event);
                }
            }
            var deferred = captureDeferred(state, world, visible);
            var pending = ((WorldServerAccess) world).getPendingTickListEntriesTreeSet();
            List<NextTickListEntry> scheduled = new ArrayList<>(Math.min(1024, pending.size()));
            Block lastBlock = null;
            for (NextTickListEntry tick : pending) {
                if (visible.test(chunkKey(tick.position))) {
                    if (lastBlock != tick.getBlock() || scheduled.size() >= MAX_SCHEDULED) {
                        checkUpdate(tick.getBlock(), scheduled.size());
                        lastBlock = tick.getBlock();
                    }
                    scheduled.add(tick);
                }
            }
            budget.retain(128 + 64L * (scheduled.size() + blockEvents.size() + deferred.size()));
            return new WorldSnapshot(Clock.capture(world), entities, loadedEntities, tiles, scheduled, blockEvents, deferred);
        }
    }

    private static SnapshotQueue<DeferredUpdate> captureDeferred(TemporalServer state, WorldServer world,
                                                                  LongPredicate visible) {
        var updates = state.pendingUpdates(world);
        var snapshot = new SnapshotQueue<DeferredUpdate>(Math.min(MAX_SCHEDULED, updates.size()));
        Block lastBlock = null;
        long lastChunk = 0;
        boolean inView = false;
        boolean first = true;
        for (var update : updates) {
            long key = updateChunk(world, update);
            if (first || key != lastChunk) {
                first = false;
                lastChunk = key;
                inView = visible.test(key);
            }
            if (inView) {
                if (!(update instanceof DeferredUpdate.Neighbor neighbor)) {
                    throw new Boundary("timewalk.history.unsupported");
                }
                if (lastBlock != neighbor.block() || snapshot.size() >= MAX_SCHEDULED) {
                    checkUpdate(neighbor.block(), snapshot.size());
                    lastBlock = neighbor.block();
                }
                snapshot.add(update);
            }
        }
        return snapshot;
    }

    private static void checkUpdate(Block block, int count) {
        if (count >= MAX_SCHEDULED) {
            throw new Boundary("timewalk.history.budget");
        }
        if (!registered(block)) {
            throw new Boundary(MODDED_BLOCK);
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
        private static final ScheduledDelta EMPTY = new ScheduledDelta(List.of(), List.of());

        static ScheduledDelta between(List<NextTickListEntry> before, List<NextTickListEntry> after,
                                      Set<NextTickListEntry> initialTicks) {
            // Filtering preserves TreeSet order, including the unique tick ID. equals()
            // only sees block and position, so a reschedule must compare by identity.
            int shared = Math.min(before.size(), after.size());
            int old = 0;
            while (old < shared && before.get(old) == after.get(old)) {
                old++;
            }
            if (old == before.size() && old == after.size()) {
                return EMPTY;
            }
            int next = old;
            List<NextTickListEntry> removed = new ArrayList<>();
            List<NextTickListEntry> added = new ArrayList<>();
            while (old < before.size() || next < after.size()) {
                var a = old < before.size() ? before.get(old) : null;
                var b = next < after.size() ? after.get(next) : null;
                if (a == b) {
                    old++;
                    next++;
                } else if (b == null || a != null && a.compareTo(b) <= 0) {
                    removed.add(a);
                    old++;
                } else {
                    if (!initialTicks.contains(b)) {
                        added.add(b);
                    }
                    next++;
                }
            }
            return new ScheduledDelta(removed, added);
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
