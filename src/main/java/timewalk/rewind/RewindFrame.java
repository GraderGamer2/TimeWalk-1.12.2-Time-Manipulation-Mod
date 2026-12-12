package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.block.BlockEventData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Checkpoint;
import timewalk.rewind.RewindState.ScheduledDelta;
import timewalk.rewind.RewindState.StateTag;
import timewalk.rewind.RewindState.WorldSnapshot;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

import static timewalk.rewind.RewindState.CHUNK_CHANGED;
import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.chunkKey;
import static timewalk.rewind.RewindState.entityPosition;
import static timewalk.rewind.RewindState.requireChunk;

/** The reversible changes in one observed dimension for one completed server tick. */
record RewindFrame(WorldDelta delta, StateTag playerBefore, long playerChunk, long weight) {
    static RewindFrame between(Checkpoint before, Checkpoint after, Long2ObjectOpenHashMap<BlockBefore> dirtyBlocks,
                               Set<NextTickListEntry> initialTicks) {
        if (!java.util.Objects.equals(before.playerTag().data().getTag("research"), after.playerTag().data().getTag("research"))) {
            throw new Boundary("timewalk.history.external");
        }
        if (!before.playerTag().data().getCompoundTag("ForgeCaps").getKeySet()
            .equals(after.playerTag().data().getCompoundTag("ForgeCaps").getKeySet())) {
            throw new Boundary("timewalk.history.unsupported");
        }
        var delta = WorldDelta.between(before.world(), before.snapshot(), after.snapshot(), dirtyBlocks, initialTicks);
        var player = before.playerTag().data();
        long playerChunk = chunkKey(new BlockPos(player.getDouble("x"), player.getDouble("y"), player.getDouble("z")));
        return new RewindFrame(delta, before.playerTag(), playerChunk, 128 + before.playerTag().weight() + delta.weight());
    }

    boolean hasChanges(StateTag playerAfter) {
        return !playerBefore.equals(playerAfter) || !delta.clock().before().equals(delta.clock().after())
            || !delta.blocks().isEmpty() || !delta.entities().isEmpty() || !delta.tiles().isEmpty()
            || !delta.scheduled().removed().isEmpty() || !delta.scheduled().added().isEmpty()
            || delta.blockEvents().differs() || delta.deferred().differs();
    }

    boolean needsChunk(WorldServer world, long key, boolean includePlayer) {
        return world == delta.world() && (includePlayer && key == playerChunk || delta.chunks().containsKey(key));
    }

    record BlockBefore(IBlockState state, Object terrain) {}

    record Change<T>(T before, T after) {
        T side(boolean reverse) {
            return reverse ? before : after;
        }
    }

    record QueueChange<T>(List<T> before, List<T> after, LongSet positions, ToLongFunction<T> positionOf) {
        static <T> QueueChange<T> between(SnapshotQueue<T> older, SnapshotQueue<T> newer, ToLongFunction<T> positionOf) {
            List<T> before = older.freeze();
            List<T> after = newer.freeze();
            if (before.equals(after)) {
                return new QueueChange<>(List.of(), List.of(), LongSets.EMPTY_SET, positionOf);
            }
            var positions = new LongOpenHashSet();
            // During Stop, the older queue is usually a prefix of the newer one.
            for (int i = 0; i < after.size(); i++) {
                positions.add(positionOf.applyAsLong(after.get(i)));
            }
            for (int i = 0; i < before.size(); i++) {
                T entry = before.get(i);
                if (i >= after.size() || entry != after.get(i)) {
                    positions.add(positionOf.applyAsLong(entry));
                }
            }
            return new QueueChange<>(before, after, positions, positionOf);
        }

        boolean differs() {
            return !positions.isEmpty();
        }

        boolean matchesAfter(List<T> current) {
            if (!differs()) {
                return true;
            }
            int index = 0;
            for (T entry : current) {
                if (contains(entry) && (index == after.size() || !after.get(index++).equals(entry))) {
                    return false;
                }
            }
            return index == after.size();
        }

        List<T> replace(List<T> current, boolean reverse) {
            List<T> target = reverse ? before : after;
            List<T> result = new ArrayList<>(current.size() + target.size());
            int insertion = -1;
            for (T update : current) {
                if (!contains(update)) {
                    result.add(update);
                } else if (insertion < 0) {
                    insertion = result.size();
                }
            }
            result.addAll(insertion < 0 ? result.size() : insertion, target);
            return result;
        }

        private boolean contains(T update) {
            return positions.contains(positionOf.applyAsLong(update));
        }
    }

    private static Object chunkIdentity(WorldServer world, long key) {
        return ((ChunkHistoryAccess) requireChunk(world, key)).timewalk$historyIdentity();
    }

    private static Object rememberChunk(WorldServer world, Long2ObjectOpenHashMap<Object> chunks, long key) {
        Object identity = chunks.get(key);
        if (identity == null) {
            identity = chunkIdentity(world, key);
            chunks.put(key, identity);
        }
        return identity;
    }

    record WorldDelta(WorldServer world, Long2ObjectOpenHashMap<Object> chunks, Change<RewindState.Clock> clock,
                              Long2ObjectOpenHashMap<Change<IBlockState>> blocks,
                              Map<UUID, Change<StateTag>> entities, Long2ObjectOpenHashMap<Change<StateTag>> tiles,
                              ScheduledDelta scheduled, QueueChange<BlockEventData> blockEvents,
                              QueueChange<DeferredUpdate> deferred) {
        static WorldDelta between(WorldServer world, WorldSnapshot before, WorldSnapshot after,
                                  Long2ObjectOpenHashMap<BlockBefore> dirtyBlocks,
                                  Set<NextTickListEntry> initialTicks) {
            var chunks = new Long2ObjectOpenHashMap<Object>();
            var changedBlocks = new Long2ObjectOpenHashMap<Change<IBlockState>>(dirtyBlocks == null ? 0 : dirtyBlocks.size());
            if (dirtyBlocks != null) {
                for (var entry : dirtyBlocks.long2ObjectEntrySet()) {
                    BlockPos pos = BlockPos.fromLong(entry.getLongKey());
                    BlockBefore old = entry.getValue();
                    Chunk chunk = requireChunk(world, chunkKey(pos));
                    // A write and terrain generation can touch the same chunk in one tick.
                    // Keep that guard local to capture. Playback checks the affected state.
                    if (((ChunkHistoryAccess) chunk).timewalk$terrainIdentity() != old.terrain()) {
                        throw new Boundary(CHUNK_CHANGED);
                    }
                    IBlockState next = chunk.getBlockState(pos);
                    if (!RewindState.registered(next.getBlock())) {
                        throw new Boundary(RewindState.MODDED_BLOCK);
                    }
                    if (!old.state().equals(next)) {
                        rememberChunk(world, chunks, chunkKey(pos));
                        changedBlocks.put(entry.getLongKey(), new Change<>(old.state(), next));
                    }
                }
            }
            Map<UUID, Change<StateTag>> entities = new LinkedHashMap<>();
            before.entities().forEach((id, old) -> {
                StateTag next = after.entities().get(id);
                if (next == null ? old.mounts().mounted() : !old.mounts().equals(next.mounts())) {
                    throw new Boundary(MOUNT);
                }
                // Keep every member of an existing riding group in the same frame.
                if (!old.equals(next) || old.mounts().mounted()) {
                    rememberEntityChunk(world, chunks, old);
                    rememberEntityChunk(world, chunks, next);
                    entities.put(id, new Change<>(old, next));
                }
            });
            after.entities().forEach((id, next) -> {
                if (!before.entities().containsKey(id)) {
                    if (next.mounts().mounted()) {
                        throw new Boundary(MOUNT);
                    }
                    rememberEntityChunk(world, chunks, next);
                    entities.put(id, new Change<>(null, next));
                }
            });
            var tiles = new Long2ObjectOpenHashMap<Change<StateTag>>(2);
            for (var entry : before.tiles().long2ObjectEntrySet()) {
                StateTag next = after.tiles().get(entry.getLongKey());
                if (entry.getValue() != next && !entry.getValue().equals(next)) {
                    rememberChunk(world, chunks, chunkKey(BlockPos.fromLong(entry.getLongKey())));
                    tiles.put(entry.getLongKey(), new Change<>(entry.getValue(), next));
                }
            }
            for (var entry : after.tiles().long2ObjectEntrySet()) {
                if (!before.tiles().containsKey(entry.getLongKey())) {
                    rememberChunk(world, chunks, chunkKey(BlockPos.fromLong(entry.getLongKey())));
                    tiles.put(entry.getLongKey(), new Change<>(null, entry.getValue()));
                }
            }
            var scheduled = ScheduledDelta.between(before.scheduled(), after.scheduled(), initialTicks);
            var events = QueueChange.between(before.blockEvents(), after.blockEvents(), event -> event.getPosition().toLong());
            var deferred = QueueChange.between(before.deferred(), after.deferred(), update ->
                update instanceof DeferredUpdate.Neighbor neighbor ? neighbor.position().toLong() : Long.MIN_VALUE);
            for (var tick : scheduled.removed()) {
                rememberChunk(world, chunks, chunkKey(tick.position));
            }
            for (var tick : scheduled.added()) {
                rememberChunk(world, chunks, chunkKey(tick.position));
            }
            for (var it = events.positions().iterator(); it.hasNext(); ) {
                rememberChunk(world, chunks, chunkKey(BlockPos.fromLong(it.nextLong())));
            }
            for (var it = deferred.positions().iterator(); it.hasNext(); ) {
                rememberChunk(world, chunks, chunkKey(BlockPos.fromLong(it.nextLong())));
            }
            return new WorldDelta(world, chunks, new Change<>(before.clock(), after.clock()), changedBlocks, entities, tiles,
                scheduled, events, deferred);
        }

        private static void rememberEntityChunk(WorldServer world, Long2ObjectOpenHashMap<Object> chunks, StateTag tag) {
            if (tag != null) {
                rememberChunk(world, chunks, chunkKey(entityPosition(tag)));
            }
        }

        boolean queuesMatch(WorldServer world, TemporalServer state) {
            return scheduled.matchesAfter(world)
                && (!blockEvents.differs() || blockEvents.matchesAfter(BlockEvents.copy(world)))
                && (!deferred.differs() || deferred.matchesAfter(state.deferred(world)));
        }

        boolean touchesTerrain(LongSet positions) {
            return blocks.keySet().longStream().anyMatch(positions::contains)
                || tiles.keySet().longStream().anyMatch(positions::contains)
                || Stream.concat(scheduled.removed().stream(), scheduled.added().stream())
                    .anyMatch(tick -> positions.contains(tick.position.toLong()))
                || blockEvents.differs() && Stream.concat(blockEvents.before().stream(), blockEvents.after().stream())
                    .anyMatch(event -> positions.contains(event.getPosition().toLong()));
        }

        long weight() {
            long bytes = 512 + 96L * (blocks.size() + chunks.size()) + scheduled.weight() + 80L * (
                blockEvents.before().size() + blockEvents.after().size() + deferred.before().size() + deferred.after().size());
            for (Change<StateTag> change : entities.values()) {
                bytes += tagWeight(change.before()) + tagWeight(change.after()) + 144;
            }
            for (Change<StateTag> change : tiles.values()) {
                bytes += tagWeight(change.before()) + tagWeight(change.after()) + 112;
            }
            return bytes;
        }
    }

    private static long tagWeight(StateTag tag) {
        return tag == null ? 0 : tag.weight();
    }
}
