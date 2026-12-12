package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.BlockEventData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import timewalk.TimeWalk;
import timewalk.mixin.EntityLivingBaseAccess;
import timewalk.mixin.WorldServerAccess;
import timewalk.net.TemporalNetwork;
import timewalk.rewind.RewindFrame.Change;
import timewalk.rewind.RewindFrame.WorldDelta;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Destination;
import timewalk.rewind.RewindState.Mounts;
import timewalk.rewind.RewindState.ScheduledDelta;
import timewalk.rewind.RewindState.StateTag;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static timewalk.rewind.RewindState.CHUNK_UNLOADED;
import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.TOPOLOGY;
import static timewalk.rewind.RewindState.chunkKey;
import static timewalk.rewind.RewindState.requireChunk;
import static timewalk.rewind.RewindState.tileAt;

/** Read-only projection and the validation, apply and rollback paths for one frame. */
final class RewindPlayback {
    private final TemporalServer state;

    RewindPlayback(TemporalServer state) {
        this.state = state;
    }

    Plan prepare(RewindFrame frame, EntityPlayerMP player, boolean immune, boolean reverse, Destination fallback) {
        if (state.rewind().solePlayer() != player || player.openContainer != player.inventoryContainer) {
            throw new Boundary(TOPOLOGY);
        }
        WorldDelta delta = frame.delta();
        WorldServer world = delta.world();
        if (player.getServerWorld() != world) {
            throw new Boundary(TOPOLOGY);
        }
        validateChunks(delta);
        for (var entry : delta.blocks().long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.fromLong(entry.getLongKey());
            if (reverse && !entry.getValue().after().equals(requireChunk(world, chunkKey(pos)).getBlockState(pos))) {
                throw changedState(world, "block", pos);
            }
        }
        if (reverse) {
            for (var entry : delta.tiles().long2ObjectEntrySet()) {
                BlockPos pos = BlockPos.fromLong(entry.getLongKey());
                StateTag actual = tileAt(world, pos);
                if (!Objects.equals(entry.getValue().after(), actual)) {
                    throw changedState(world, "block entity", pos);
                }
            }
        }
        if (reverse && !delta.queuesMatch(world, state)) {
            throw changedState(world, "pending updates", "queue");
        }
        Map<UUID, Entity> newEntities = new LinkedHashMap<>();
        for (var change : delta.entities().entrySet()) {
            UUID id = change.getKey();
            StateTag target = change.getValue().side(reverse);
            Entity existing = world.getEntityFromUuid(id);
            if (existing != null && existing.isDead) {
                existing = null;
            }
            if (reverse && (existing == null) != (change.getValue().after() == null)) {
                throw changedState(world, "entity", id);
            }
            if (reverse && existing != null && !Mounts.capture(existing).equals(change.getValue().after().mounts())) {
                throw new Boundary(MOUNT);
            }
            if (target == null) {
                continue;
            }
            if (existing != null && !target.data().getString("id").equals(String.valueOf(EntityList.getKey(existing)))) {
                throw changedState(world, "entity type", id);
            }
            if (existing == null) {
                Entity entity = EntityList.createEntityFromNBT(target.data().copy(), world);
                if (entity == null || !id.equals(entity.getUniqueID())
                    || !target.data().getString("id").equals(String.valueOf(EntityList.getKey(entity)))) {
                    throw new Boundary("timewalk.history.unsupported");
                }
                newEntities.put(id, entity);
            }
        }

        var target = frame.playerBefore().data();
        Destination preferred = fallback != null ? fallback
            : immune ? new Destination(player.posX, player.posY, player.posZ)
            : new Destination(target.getDouble("x"), target.getDouble("y"), target.getDouble("z"));
        Destination safe = findLanding(player, delta, preferred, reverse);
        return new Plan(newEntities, safe);
    }

    private static void validateChunks(WorldDelta delta) {
        WorldServer world = delta.world();
        for (var dependency : delta.chunks().long2ObjectEntrySet()) {
            long key = dependency.getLongKey();
            Chunk chunk = RewindState.loadedChunk(world, key);
            if (chunk == null || ((ChunkHistoryAccess) chunk).timewalk$historyIdentity() != dependency.getValue()) {
                TimeWalk.LOG.debug("Rewind needs unavailable chunk {},{} in dimension {}", (int) key,
                    (int) (key >>> 32), world.provider.getDimension());
                throw new Boundary(CHUNK_UNLOADED);
            }
        }
    }

    private static Boundary changedState(WorldServer world, String resource, Object key) {
        TimeWalk.LOG.debug("Rewind found a changed {} at {} in dimension {}", resource, key, world.provider.getDimension());
        return new Boundary("timewalk.history.state_changed");
    }

    void apply(RewindFrame frame, Plan plan, EntityPlayerMP player, StateTag playerState, StateTag previousPlayerState,
                       boolean immune, boolean reverse) {
        WorldDelta delta = frame.delta();
        WorldServer world = delta.world();
        for (var entry : delta.blocks().long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.fromLong(entry.getLongKey());
            IBlockState block = entry.getValue().side(reverse);
            if (world.getBlockState(pos) != block && !world.setBlockState(pos, block, 18)) {
                throw new IllegalStateException("Block restoration failed at " + pos);
            }
        }
        for (var entry : delta.tiles().long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.fromLong(entry.getLongKey());
            StateTag tag = entry.getValue().side(reverse);
            if (tag == null) {
                world.removeTileEntity(pos);
                continue;
            }
            TileEntity tile = world.getTileEntity(pos);
            if (tile != null && !tag.data().getString("id").equals(String.valueOf(TileEntity.getKey(tile.getClass())))) {
                world.removeTileEntity(pos);
                tile = null;
            }
            if (tile == null) {
                tile = TileEntity.create(world, tag.data().copy());
                if (tile == null || !pos.equals(tile.getPos())) {
                    throw new IllegalStateException("Tile restoration failed at " + pos);
                }
                world.setTileEntity(pos, tile);
            } else {
                tile.readFromNBT(tag.data().copy());
            }
            tile.updateContainingBlockInfo();
            world.getChunk(pos).markDirty();
            IBlockState block = world.getBlockState(pos);
            world.notifyBlockUpdate(pos, block, block, 2);
        }
        List<TemporalNetwork.Pose> poses = new ArrayList<>();
        for (var change : delta.entities().entrySet()) {
            UUID id = change.getKey();
            StateTag tag = change.getValue().side(reverse);
            Entity entity = world.getEntityFromUuid(id);
            if (tag == null || entity != null && entity.isDead) {
                if (entity != null) {
                    world.removeEntityDangerously(entity);
                }
                if (tag == null) {
                    continue;
                }
                entity = null;
            }
            if (entity == null) {
                entity = plan.created().get(id);
                if (entity == null || !world.spawnEntity(entity)) {
                    throw new IllegalStateException("Entity restoration failed for " + id);
                }
            } else {
                entity.readFromNBT(tag.data().copy());
                world.updateEntityWithOptionalForce(entity, false);
            }
            var data = tag.data();
            // Vanilla normalizes yaw and pitch on an NBT read. Keep the exact
            // recorded angles so another rewind can cross the same frame.
            var rotation = data.getTagList("Rotation", 5);
            entity.rotationYaw = rotation.getFloatAt(0);
            entity.rotationPitch = rotation.getFloatAt(1);
            entity.ticksExisted = tag.ticks();
            RewindState.restoreBurningFlag(entity, data);
            if (entity instanceof EntityLivingBase living) {
                ((EntityLivingBaseAccess) living).timewalk$setHandledDeath(data.getBoolean("TimeWalkHandledDeath"));
            }
            poses.add(new TemporalNetwork.Pose(entity));
        }
        delta.scheduled().apply(world, reverse);
        if (delta.blockEvents().differs()) {
            BlockEvents.replace(world, delta.blockEvents().replace(BlockEvents.copy(world), reverse));
        }
        if (delta.deferred().differs()) {
            state.setDeferred(world, delta.deferred().replace(state.deferred(world), reverse));
        }
        delta.clock().side(reverse).apply(world);
        TemporalNetwork.sendMotion(world, poses);
        PlayerSnapshot.apply(player, playerState, previousPlayerState, immune, plan.destination());
    }

    private Destination findLanding(EntityPlayerMP player, WorldDelta delta, Destination preferred, boolean reverse) {
        if (safe(player, delta, preferred, reverse)) {
            return preferred;
        }
        for (int y = 0; y <= 4; y++) {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    var candidate = new Destination(preferred.x() + x, preferred.y() + y, preferred.z() + z);
                    if (safe(player, delta, candidate, reverse)) {
                        return candidate;
                    }
                }
            }
        }
        throw new Boundary("timewalk.history.collision");
    }

    private boolean safe(EntityPlayerMP player, WorldDelta delta, Destination position, boolean reverse) {
        WorldServer world = delta.world();
        AxisAlignedBB box = player.getEntityBoundingBox().offset(position.x() - player.posX,
            position.y() - player.posY, position.z() - player.posZ);
        if (box.minY < 0 || box.maxY >= world.getActualHeight()
            || !world.getWorldBorder().contains(position.block())
            || !world.isAreaLoaded(new BlockPos(box.minX - 1, box.minY, box.minZ - 1),
                new BlockPos(box.maxX + 1, box.maxY, box.maxZ + 1), false)) {
            return false;
        }
        List<AxisAlignedBB> collisions = new ArrayList<>(1);
        for (BlockPos pos : BlockPos.getAllInBox(new BlockPos(box.minX, box.minY, box.minZ),
            new BlockPos(box.maxX, box.maxY, box.maxZ))) {
            Change<IBlockState> change = delta.blocks().get(pos.toLong());
            IBlockState block = change == null ? world.getBlockState(pos) : change.side(reverse);
            block.addCollisionBoxToList(world, pos, box, collisions, player, false);
            if (!collisions.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    record Plan(Map<UUID, Entity> created, Destination destination) {}

    /** Validates consecutive frames without mutating the live world. One dimension is recorded at a time. */
    final class Projection {
        private final Long2ObjectOpenHashMap<IBlockState> blocks = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<StateTag> tiles = new Long2ObjectOpenHashMap<>();
        private final Map<UUID, StateTag> entities = new HashMap<>();
        private Map<NextTickListEntry, NextTickListEntry> ticks;
        private List<BlockEventData> blockEvents;
        private List<DeferredUpdate> deferred;

        void rewind(WorldDelta delta) {
            validateChunks(delta);
            WorldServer world = delta.world();
            for (var entry : delta.blocks().long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                BlockPos pos = BlockPos.fromLong(key);
                IBlockState actual = blocks.get(key);
                if (actual == null) {
                    actual = requireChunk(world, chunkKey(pos)).getBlockState(pos);
                }
                if (!entry.getValue().after().equals(actual)) {
                    throw changedState(world, "block", pos);
                }
                blocks.put(key, entry.getValue().before());
            }
            for (var entry : delta.tiles().long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                BlockPos pos = BlockPos.fromLong(key);
                StateTag actual = tiles.containsKey(key) ? tiles.get(key) : tileAt(world, pos);
                if (!Objects.equals(entry.getValue().after(), actual)) {
                    throw changedState(world, "block entity", pos);
                }
                tiles.put(key, entry.getValue().before());
            }
            for (var entry : delta.entities().entrySet()) {
                UUID id = entry.getKey();
                Entity live = entities.containsKey(id) ? null : world.getEntityFromUuid(id);
                StateTag actual = live == null || live.isDead ? entities.get(id) : RewindState.entityTag(live);
                StateTag expected = entry.getValue().after();
                if (!Objects.equals(expected, actual)) {
                    if (TimeWalk.LOG.isDebugEnabled()) {
                        logEntityDifference(id, expected, actual);
                    }
                    throw changedState(world, "entity", id);
                }
                entities.put(id, entry.getValue().before());
            }
            rewindTicks(delta);
            if (delta.blockEvents().differs()) {
                if (blockEvents == null) {
                    blockEvents = BlockEvents.copy(world);
                }
                if (!delta.blockEvents().matchesAfter(blockEvents)) {
                    throw changedState(world, "block events", "queue");
                }
                blockEvents = delta.blockEvents().replace(blockEvents, true);
            }
            if (delta.deferred().differs()) {
                if (deferred == null) {
                    deferred = state.deferred(world);
                }
                if (!delta.deferred().matchesAfter(deferred)) {
                    throw changedState(world, "deferred updates", "queue");
                }
                deferred = delta.deferred().replace(deferred, true);
            }
        }

        private static void logEntityDifference(UUID id, StateTag expected, StateTag actual) {
            if (expected == null || actual == null) {
                TimeWalk.LOG.debug("Rewind entity {} expected presence={} actual presence={}", id, expected != null, actual != null);
                return;
            }
            Set<String> keys = new HashSet<>(expected.data().getKeySet());
            keys.addAll(actual.data().getKeySet());
            keys.removeIf(key -> Objects.equals(expected.data().getTag(key), actual.data().getTag(key)));
            TimeWalk.LOG.debug("Rewind entity {} ({}) differs in fields {}", id, expected.data().getString("id"), keys);
        }

        private void rewindTicks(WorldDelta delta) {
            ScheduledDelta scheduled = delta.scheduled();
            if (scheduled.added().isEmpty() && scheduled.removed().isEmpty()) {
                return;
            }
            WorldServer world = delta.world();
            if (ticks == null) {
                ticks = new HashMap<>();
                for (NextTickListEntry tick : ((WorldServerAccess) world).getPendingTickListEntriesTreeSet()) {
                    if (state.rewind().isObserved(world, tick.position)) {
                        ticks.put(tick, tick);
                    }
                }
            }
            for (NextTickListEntry tick : scheduled.added()) {
                if (ticks.remove(tick) != tick) {
                    throw changedState(world, "scheduled update", tick.position);
                }
            }
            for (NextTickListEntry tick : scheduled.removed()) {
                if (ticks.putIfAbsent(tick, tick) != null) {
                    throw changedState(world, "scheduled update", tick.position);
                }
            }
        }
    }
}
