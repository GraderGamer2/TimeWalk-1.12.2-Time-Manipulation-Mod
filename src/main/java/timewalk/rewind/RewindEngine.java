package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.block.BlockEventData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.DimensionManager;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.History;
import timewalk.engine.TemporalMode;
import timewalk.mixin.EntityLivingBaseAccess;
import timewalk.mixin.WorldServerAccess;
import timewalk.net.TemporalNetwork;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Budget;
import timewalk.rewind.RewindState.Checkpoint;
import timewalk.rewind.RewindState.Destination;
import timewalk.rewind.RewindState.Mounts;
import timewalk.rewind.RewindState.PlayerSnapshot;
import timewalk.rewind.RewindState.ScheduledDelta;
import timewalk.rewind.RewindState.StateTag;
import timewalk.rewind.RewindState.WorldSnapshot;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.chunkKey;

public final class RewindEngine {
    private static final int MAX_BLOCKS_PER_FRAME = 16_384;
    private static final int MAX_DELAYED_UNLOADS = 256;
    private static final int MIB = 1 << 20;
    private static final String EMPTY = "timewalk.history.empty";
    private static final String TOPOLOGY = "timewalk.history.topology";
    private static final String CHUNK_CHANGED = "timewalk.history.chunk_changed";
    private static final String CHUNK_UNLOADED = "timewalk.history.chunk_unloaded";

    private final TemporalServer state;
    private final History<Frame> history = new History<>();
    private final Map<WorldServer, Long2ObjectOpenHashMap<BlockBefore>> blocks = new IdentityHashMap<>();
    private final Set<Chunk> arrivals = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<NextTickListEntry> initialTicks = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Chunk, Long> delayedUnloads = new IdentityHashMap<>();

    private Checkpoint baseline;
    private Population population;
    private Budget streamingBudget;
    private int blockCount;
    private boolean validating;
    private boolean restoring;
    private boolean closed;
    private String reason = EMPTY;

    public RewindEngine(TemporalServer state) {
        this.state = state;
    }

    public boolean isRecording() {
        return baseline != null && !restoring && state.mode() != TemporalMode.REWINDING;
    }

    public boolean isRestoring() {
        return restoring;
    }

    public boolean isPopulating() {
        return population != null;
    }

    public boolean keepsUnloadQueued(Chunk chunk) {
        return validating || restoring || delayedUnloads.containsKey(chunk);
    }

    public boolean available() {
        return history.size() != 0;
    }

    public String reason() {
        return reason;
    }

    public void boundary(String key) {
        if (!restoring) {
            reason = key;
            history.clear();
            baseline = null;
            clearFrameChanges();
        }
    }

    public void chunkChanged(Chunk chunk, boolean loading) {
        var world = (WorldServer) chunk.getWorld();
        long key = ChunkPos.asLong(chunk.x, chunk.z);
        if (world.getChunkProvider().loadedChunks.get(key) != chunk) {
            return;
        }
        if (!loading) {
            delayedUnloads.remove(chunk);
            boolean includePlayer = !TimeWalkConfig.rewind.temporalImmunity;
            if (history.discardThroughNewestMatch(frame -> frame.needsChunk(world, key, includePlayer)) && !available()) {
                reason = CHUNK_UNLOADED;
            }
        }
        if (!isRecording()) {
            return;
        }
        WorldSnapshot previous = baseline.worlds().get(world);
        if (previous == null) {
            boundary(TOPOLOGY);
            return;
        }
        try {
            reserveStreamingChange();
            if (loading) {
                arrivals.add(chunk);
                for (NextTickListEntry tick : pendingTicks(world)) {
                    if (chunkKey(tick.position) == key) {
                        rememberInitialTick(tick);
                    }
                }
            } else {
                arrivals.remove(chunk);
                removeDepartingTicks(world, previous.scheduled(), key);
            }
            // Register stored resources at arrival and remove unchanged resources on departure.
            // A change in a departing chunk cannot be rolled back with the other side of a transfer.
            for (var section : chunk.getEntityLists()) {
                for (Entity entity : section) {
                    if (!RewindState.records(entity)) {
                        continue;
                    }
                    UUID id = entity.getUniqueID();
                    StateTag tag = RewindState.entityTag(entity);
                    streamingBudget.retain(tag.weight());
                    if (loading) {
                        previous.entities().putIfAbsent(id, tag);
                    } else if (!tag.equals(previous.entities().remove(id))) {
                        throw new Boundary(CHUNK_CHANGED);
                    }
                }
            }
            for (TileEntity tile : chunk.getTileEntityMap().values()) {
                if (tile.isInvalid()) {
                    continue;
                }
                long pos = tile.getPos().toLong();
                StateTag tag = RewindState.tileTag(tile);
                streamingBudget.retain(tag.weight());
                if (loading) {
                    previous.tiles().putIfAbsent(pos, tag);
                } else if (!tag.equals(previous.tiles().remove(pos))) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            }
        } catch (Boundary invalid) {
            boundary(invalid.key);
        } catch (RuntimeException failure) {
            close();
            TimeWalk.LOG.error("TimeWalk disabled rewind after chunk state capture failed", failure);
        }
    }

    public void refreshChunkUnloads(WorldServer world, Set<Long> pending) {
        if (delayedUnloads.isEmpty()) {
            return;
        }
        var provider = world.getChunkProvider();
        var persistent = world.getPersistentChunks();
        for (var iterator = delayedUnloads.keySet().iterator(); iterator.hasNext(); ) {
            Chunk chunk = iterator.next();
            if (chunk.getWorld() != world) {
                continue;
            }
            long key = ChunkPos.asLong(chunk.x, chunk.z);
            if (provider.loadedChunks.get(key) != chunk) {
                iterator.remove();
                continue;
            }
            if (world.getPlayerChunkMap().contains(chunk.x, chunk.z) || persistent.containsKey(chunk.getPos())
                || !world.provider.canDropChunk(chunk.x, chunk.z)) {
                chunk.unloadQueued = false;
                iterator.remove();
            } else if (!chunk.unloadQueued || !pending.contains(key)) {
                // Lighting and other lookups can clear the flag between provider ticks.
                provider.queueUnload(chunk);
            }
        }
    }

    public boolean delayChunkUnload(WorldServer world, Chunk chunk) {
        if (!available()) {
            return false;
        }
        Long since = delayedUnloads.get(chunk);
        if (since == null && delayedUnloads.size() >= MAX_DELAYED_UNLOADS) {
            return false;
        }
        long now = System.nanoTime();
        if (state.mode() != TemporalMode.REWINDING) {
            history.expire(now);
            if (since != null && now - since >= History.MAX_NANOS) {
                return false;
            }
        }
        long key = ChunkPos.asLong(chunk.x, chunk.z);
        boolean includePlayer = !TimeWalkConfig.rewind.temporalImmunity;
        if (!history.anyMatch(frame -> frame.needsChunk(world, key, includePlayer))) {
            return false;
        }
        if (since == null) {
            delayedUnloads.put(chunk, now);
        }
        return true;
    }

    public void worldUnloaded(WorldServer world) {
        delayedUnloads.keySet().removeIf(chunk -> chunk.getWorld() == world);
        boundary(TOPOLOGY);
    }

    private void removeDepartingTicks(WorldServer world, List<NextTickListEntry> scheduled, long key) {
        // A departing chunk can keep unchanged updates in the save file. Preserve those
        // updates and end the history window if a real queue change cannot be restored.
        Set<NextTickListEntry> tracked = Collections.newSetFromMap(new IdentityHashMap<>());
        for (NextTickListEntry tick : scheduled) {
            if (chunkKey(tick.position) == key) {
                tracked.add(tick);
            }
        }
        for (NextTickListEntry tick : pendingTicks(world)) {
            if (chunkKey(tick.position) == key && !tracked.remove(tick) && !initialTicks.contains(tick)) {
                throw new Boundary(CHUNK_CHANGED);
            }
        }
        if (!tracked.isEmpty()) {
            throw new Boundary(CHUNK_CHANGED);
        }
        scheduled.removeIf(tick -> chunkKey(tick.position) == key);
    }

    public void populateChunk(Chunk chunk, Runnable populate) {
        if (chunk.isTerrainPopulated() || !isRecording() && state.mode() != TemporalMode.REWINDING) {
            state.serviceChunks(populate);
            return;
        }
        var world = (WorldServer) chunk.getWorld();
        if (isRecording()) {
            arrivals.add(chunk);
        }
        Population previous = population;
        if (previous != null && previous.world == world) {
            state.serviceChunks(populate);
            return;
        }
        Population work = new Population(world);
        try {
            reserveStreamingChange();
            streamingBudget.retain(48L * pendingTicks(world).size());
            work.ticksBefore.addAll(pendingTicks(world));
        } catch (Boundary invalid) {
            boundary(invalid.key);
            work.tracking = false;
        }
        population = work;
        try {
            state.serviceChunks(populate);
        } finally {
            population = previous;
        }
        if (!work.tracking || !isRecording() && !available()) {
            return;
        }
        try {
            finishPopulation(work);
        } catch (Boundary invalid) {
            boundary(invalid.key);
        }
    }

    private void finishPopulation(Population work) {
        var scheduled = pendingTicks(work.world);
        WorldSnapshot old = isRecording() ? baseline.worlds().get(work.world) : null;
        Set<NextTickListEntry> added = new HashSet<>();
        for (NextTickListEntry tick : scheduled) {
            if (!work.ticksBefore.contains(tick)) {
                work.positions.add(tick.position.toLong());
                if (old != null) {
                    rememberInitialTick(tick);
                    added.add(tick);
                }
            }
        }
        for (NextTickListEntry tick : work.ticksBefore) {
            if (!scheduled.contains(tick)) {
                work.positions.add(tick.position.toLong());
            }
        }
        if (old != null) {
            for (NextTickListEntry tick : old.scheduled()) {
                if (added.contains(tick) && !work.ticksBefore.contains(tick)) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            }
            old.scheduled().removeIf(tick -> work.ticksBefore.contains(tick) && !scheduled.contains(tick));
            for (long pos : work.tiles) {
                StateTag generated = tileAt(work.world, BlockPos.fromLong(pos));
                if (generated == null) {
                    old.tiles().remove(pos);
                } else {
                    streamingBudget.retain(generated.weight());
                    old.tiles().put(pos, generated);
                }
            }
        }
        if (!work.positions.isEmpty() && history.discardThroughNewestMatch(frame -> frame.touchesTerrain(work)) && !available()) {
            reason = CHUNK_CHANGED;
        }
    }

    private void reserveStreamingChange() {
        if (streamingBudget == null) {
            streamingBudget = new Budget((long) TimeWalkConfig.rewind.historyMiB * MIB / 8);
        }
        streamingBudget.retain(96);
    }

    private void rememberInitialTick(NextTickListEntry tick) {
        if (initialTicks.add(tick)) {
            streamingBudget.retain(48);
        }
    }

    private static Set<NextTickListEntry> pendingTicks(WorldServer world) {
        return ((WorldServerAccess) world).getPendingTickListEntriesTreeSet();
    }

    public void blockChanged(Chunk chunk, BlockPos pos, IBlockState oldState, IBlockState newState) {
        var world = (WorldServer) chunk.getWorld();
        if (population != null && population.world == world) {
            trackTerrainWrite(world, pos, oldState, newState);
            return;
        }
        if (!isRecording()) {
            return;
        }
        if (state.isServicingChunks() && (arrivals.contains(chunk) || !chunk.isTerrainPopulated())) {
            return;
        }
        if (!RewindState.isVanilla(oldState.getBlock().getRegistryName())
            || !RewindState.isVanilla(newState.getBlock().getRegistryName())) {
            boundary(RewindState.MODDED_BLOCK);
            return;
        }
        if (blockCount >= MAX_BLOCKS_PER_FRAME || !baseline.worlds().containsKey(world)) {
            boundary("timewalk.history.budget");
            return;
        }
        var changes = blocks.computeIfAbsent(world, ignored -> new Long2ObjectOpenHashMap<>());
        if (!changes.containsKey(pos.toLong())) {
            changes.put(pos.toLong(), new BlockBefore(oldState, ((ChunkHistoryAccess) chunk).timewalk$terrainIdentity()));
            blockCount++;
        }
    }

    private void trackTerrainWrite(WorldServer world, BlockPos pos, IBlockState oldState, IBlockState newState) {
        if (!population.tracking || !isRecording() && !available()) {
            return;
        }
        long key = pos.toLong();
        try {
            if (population.positions.add(key)) {
                streamingBudget.retain(48);
            }
            if (!isRecording()) {
                return;
            }
            var changes = blocks.get(world);
            if (changes != null && changes.containsKey(key)) {
                throw new Boundary(CHUNK_CHANGED);
            }
            if ((oldState.getBlock().hasTileEntity(oldState) || newState.getBlock().hasTileEntity(newState))
                && population.tiles.add(key)) {
                WorldSnapshot before = baseline.worlds().get(world);
                if (before == null || !Objects.equals(before.tiles().get(key), tileAt(world, pos))) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            }
        } catch (Boundary invalid) {
            population.tracking = false;
            boundary(invalid.key);
        }
    }

    private static StateTag tileAt(WorldServer world, BlockPos pos) {
        Chunk chunk = RewindState.loadedChunk(world, chunkKey(pos));
        TileEntity tile = chunk == null ? null : chunk.getTileEntity(pos, Chunk.EnumCreateEntityType.CHECK);
        return tile == null || tile.isInvalid() ? null : RewindState.tileTag(tile);
    }

    public void record() {
        record(System.nanoTime(), true);
    }

    private void record(long now, boolean append) {
        if (closed) {
            return;
        }
        EntityPlayerMP player = solePlayer();
        if (player == null) {
            if (baseline != null || available()) {
                boundary("timewalk.history.session");
            }
            return;
        }
        long budget = (long) TimeWalkConfig.rewind.historyMiB * MIB;
        try {
            Checkpoint next = Checkpoint.capture(state, worlds(), player, new Budget(budget / 8));
            if (append && baseline != null) {
                if (next.player() != baseline.player() || !next.worlds().keySet().equals(baseline.worlds().keySet())) {
                    boundary(TOPOLOGY);
                } else {
                    Frame frame = Frame.between(baseline, next, blocks, initialTicks);
                    if (history.add(frame, now, frame.weight(), budget * 3 / 4)) {
                        reason = EMPTY;
                    } else {
                        reason = "timewalk.history.budget";
                    }
                }
            }
            baseline = next;
            clearFrameChanges();
        } catch (Boundary boundary) {
            boundary(boundary.key);
        } catch (RuntimeException failure) {
            close();
            reason = "timewalk.history.unsupported";
            TimeWalk.LOG.error("TimeWalk disabled rewind after a state capture failed", failure);
        }
    }

    public boolean begin(EntityPlayerMP player) {
        if (solePlayer() != player) {
            reason = "timewalk.history.session";
            return false;
        }
        if (player.isRiding() || player.isBeingRidden() || player.isPlayerSleeping()) {
            reason = MOUNT;
            return false;
        }
        if (player.openContainer != player.inventoryContainer || !player.inventory.getItemStack().isEmpty()
            || PlayerSnapshot.hasCraftingInputs(player) || player.isHandActive()) {
            reason = "timewalk.history.container";
            return false;
        }
        if (closed) {
            return false;
        }
        long now = System.nanoTime();
        // Cover jobs that ran after the last completed server tick before suspending forward ticks.
        record(now, true);
        history.expire(now);
        TimeWalk.LOG.debug("Rewind requested with {} recorded frames ({})", history.size(), reason);
        if (!available()) {
            return false;
        }
        baseline = null;
        return true;
    }

    public boolean step(EntityPlayerMP player, boolean immune) {
        Frame frame = history.newest();
        if (frame == null) {
            return false;
        }
        Plan reverse;
        StateTag currentPlayer;
        validating = true;
        try {
            reverse = prepare(frame, player, immune, true, null);
            currentPlayer = PlayerSnapshot.capture(player);
        } catch (Boundary invalid) {
            boundary(invalid.key);
            return false;
        } catch (RuntimeException failure) {
            close();
            TimeWalk.LOG.error("TimeWalk disabled rewind after restoration validation failed", failure);
            return false;
        } finally {
            validating = false;
        }
        Destination currentPosition = new Destination(player.posX, player.posY, player.posZ);
        RuntimeException failure = null;
        restoring = true;
        try {
            apply(frame, reverse, player, frame.playerBefore(), currentPlayer, immune, true);
            history.removeNewest();
        } catch (RuntimeException original) {
            failure = original;
            try {
                Plan rollback = prepare(frame, player, immune, false, currentPosition);
                apply(frame, rollback, player, currentPlayer, null, immune, false);
            } catch (RuntimeException rollbackFailure) {
                original.addSuppressed(rollbackFailure);
            }
        } finally {
            restoring = false;
        }
        if (failure != null) {
            TimeWalk.LOG.error("TimeWalk disabled rewind after frame application failed", failure);
            close();
            return false;
        }
        return true;
    }

    public void end() {
        baseline = null;
        clearFrameChanges();
        record(System.nanoTime(), false);
    }

    public void close() {
        closed = true;
        boundary("timewalk.history.unsupported");
    }

    private EntityPlayerMP solePlayer() {
        var players = state.server().getPlayerList().getPlayers();
        return state.server().isDedicatedServer() || players.size() != 1 ? null : players.getFirst();
    }

    private List<WorldServer> worlds() {
        return Arrays.stream(DimensionManager.getWorlds())
            .filter(world -> world.getMinecraftServer() == state.server())
            .sorted(Comparator.comparingInt(world -> world.provider.getDimension())).toList();
    }

    private void clearFrameChanges() {
        blocks.clear();
        blockCount = 0;
        arrivals.clear();
        initialTicks.clear();
        streamingBudget = null;
    }

    private Plan prepare(Frame frame, EntityPlayerMP player, boolean immune, boolean reverse, Destination fallback) {
        if (solePlayer() != player || player.openContainer != player.inventoryContainer) {
            throw new Boundary(TOPOLOGY);
        }
        if (!worlds().equals(frame.worlds().stream().map(WorldDelta::world).toList())) {
            throw new Boundary(TOPOLOGY);
        }
        Map<WorldDelta, Map<UUID, Entity>> created = new IdentityHashMap<>();
        WorldDelta playerWorld = null;
        for (WorldDelta delta : frame.worlds()) {
            WorldServer world = delta.world();
            if (world == player.world) {
                playerWorld = delta;
            }
            for (var dependency : delta.chunks().long2ObjectEntrySet()) {
                long key = dependency.getLongKey();
                Chunk chunk = RewindState.loadedChunk(world, key);
                if (chunk == null || ((ChunkHistoryAccess) chunk).timewalk$historyIdentity() != dependency.getValue()) {
                    TimeWalk.LOG.debug("Rewind needs unavailable chunk {},{} in dimension {}", (int) key,
                        (int) (key >>> 32), world.provider.getDimension());
                    throw new Boundary(CHUNK_UNLOADED);
                }
            }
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
                if (existing == null) {
                    Entity entity = EntityList.createEntityFromNBT(target.data().copy(), world);
                    if (entity == null || !id.equals(entity.getUniqueID())) {
                        throw new Boundary("timewalk.history.unsupported");
                    }
                    newEntities.put(id, entity);
                }
            }
            created.put(delta, newEntities);
        }

        if (playerWorld == null) {
            throw new Boundary(TOPOLOGY);
        }
        var target = frame.playerBefore().data();
        Destination preferred = fallback != null ? fallback
            : immune ? new Destination(player.posX, player.posY, player.posZ)
            : new Destination(target.getDouble("x"), target.getDouble("y"), target.getDouble("z"));
        Destination safe = findLanding(player, playerWorld, preferred, reverse);
        return new Plan(created, safe);
    }

    private static Boundary changedState(WorldServer world, String resource, Object key) {
        TimeWalk.LOG.debug("Rewind found a changed {} at {} in dimension {}", resource, key, world.provider.getDimension());
        return new Boundary("timewalk.history.state_changed");
    }

    private void apply(Frame frame, Plan plan, EntityPlayerMP player, StateTag playerState, StateTag previousPlayerState,
                       boolean immune, boolean reverse) {
        for (WorldDelta delta : frame.worlds()) {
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
                if (tile == null) {
                    tile = TileEntity.create(world, tag.data().copy());
                    if (tile == null) {
                        throw new IllegalStateException("Tile restoration failed at " + pos);
                    }
                    world.setTileEntity(pos, tile);
                } else {
                    tile.readFromNBT(tag.data().copy());
                }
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
                    entity = plan.created().get(delta).get(id);
                    if (entity == null || !world.spawnEntity(entity)) {
                        throw new IllegalStateException("Entity restoration failed for " + id);
                    }
                } else {
                    entity.readFromNBT(tag.data().copy());
                    world.updateEntityWithOptionalForce(entity, false);
                }
                entity.ticksExisted = tag.data().getInteger("TimeWalkTicks");
                if (entity instanceof EntityLivingBase living) {
                    ((EntityLivingBaseAccess) living).timewalk$setHandledDeath(tag.data().getBoolean("TimeWalkHandledDeath"));
                }
                poses.add(new TemporalNetwork.Pose(entity));
            }
            delta.scheduled().apply(world, reverse);
            if (delta.blockEvents().differs()) {
                BlockEvents.replace(world, delta.blockEvents().side(reverse));
            }
            if (delta.deferred().differs()) {
                state.setDeferred(world, delta.deferred().side(reverse));
            }
            delta.clock().side(reverse).apply(world);
            TemporalNetwork.sendMotion(world, poses);
        }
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

    private record Plan(Map<WorldDelta, Map<UUID, Entity>> created, Destination destination) {}

    private static final class Population {
        final WorldServer world;
        final Set<NextTickListEntry> ticksBefore = Collections.newSetFromMap(new IdentityHashMap<>());
        final LongSet positions = new LongOpenHashSet();
        final LongSet tiles = new LongOpenHashSet();
        boolean tracking = true;

        Population(WorldServer world) {
            this.world = world;
        }
    }

    private record BlockBefore(IBlockState state, Object terrain) {}

    private record Change<T>(T before, T after) {
        T side(boolean reverse) {
            return reverse ? before : after;
        }

        boolean differs() {
            return !Objects.equals(before, after);
        }
    }

    private static Object chunkIdentity(WorldServer world, long key) {
        return ((ChunkHistoryAccess) requireChunk(world, key)).timewalk$historyIdentity();
    }

    private static Chunk requireChunk(WorldServer world, long key) {
        Chunk chunk = RewindState.loadedChunk(world, key);
        if (chunk == null) {
            throw new Boundary(CHUNK_UNLOADED);
        }
        return chunk;
    }

    private static Object rememberChunk(WorldServer world, Long2ObjectOpenHashMap<Object> chunks, long key) {
        Object identity = chunks.get(key);
        if (identity == null) {
            identity = chunkIdentity(world, key);
            chunks.put(key, identity);
        }
        return identity;
    }

    private static BlockPos entityPosition(StateTag tag) {
        var pos = tag.data().getTagList("Pos", 6);
        if (pos.tagCount() != 3) {
            throw new Boundary("timewalk.history.unsupported");
        }
        return new BlockPos(pos.getDoubleAt(0), pos.getDoubleAt(1), pos.getDoubleAt(2));
    }

    private record WorldDelta(WorldServer world, Long2ObjectOpenHashMap<Object> chunks, Change<RewindState.Clock> clock,
                              Long2ObjectOpenHashMap<Change<IBlockState>> blocks,
                              Map<UUID, Change<StateTag>> entities, Long2ObjectOpenHashMap<Change<StateTag>> tiles,
                              ScheduledDelta scheduled, Change<List<BlockEventData>> blockEvents,
                              Change<List<DeferredUpdate>> deferred) {
        static WorldDelta between(WorldServer world, WorldSnapshot before, WorldSnapshot after,
                                  Long2ObjectOpenHashMap<BlockBefore> dirtyBlocks,
                                  Set<NextTickListEntry> initialTicks) {
            var chunks = new Long2ObjectOpenHashMap<Object>();
            var changedBlocks = new Long2ObjectOpenHashMap<Change<IBlockState>>();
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
            var tiles = new Long2ObjectOpenHashMap<Change<StateTag>>();
            for (var entry : before.tiles().long2ObjectEntrySet()) {
                StateTag next = after.tiles().get(entry.getLongKey());
                if (!entry.getValue().equals(next)) {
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
            var events = new Change<>(before.blockEvents(), after.blockEvents());
            var deferred = new Change<>(before.deferred(), after.deferred());
            Stream.concat(scheduled.removed().stream(), scheduled.added().stream()).forEach(tick ->
                rememberChunk(world, chunks, chunkKey(tick.position)));
            if (events.differs()) {
                Stream.concat(events.before().stream(), events.after().stream()).forEach(event ->
                    rememberChunk(world, chunks, chunkKey(event.getPosition())));
            }
            if (deferred.differs()) {
                Stream.concat(deferred.before().stream(), deferred.after().stream()).forEach(update -> {
                    if (update instanceof DeferredUpdate.Neighbor neighbor) {
                        rememberChunk(world, chunks, chunkKey(neighbor.position()));
                    }
                });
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
                && (!blockEvents.differs() || blockEvents.after().equals(BlockEvents.copy(world)))
                && (!deferred.differs() || deferred.after().equals(state.deferred(world)));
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

    private record Frame(List<WorldDelta> worlds, StateTag playerBefore, WorldServer playerWorld, long playerChunk,
                         long weight) {
        static Frame between(Checkpoint before, Checkpoint after,
                             Map<WorldServer, Long2ObjectOpenHashMap<BlockBefore>> dirtyBlocks,
                             Set<NextTickListEntry> initialTicks) {
            List<WorldDelta> changes = new ArrayList<>();
            long weight = 128 + before.playerTag().weight();
            for (var entry : before.worlds().entrySet()) {
                WorldServer world = entry.getKey();
                WorldDelta delta = WorldDelta.between(world, entry.getValue(), after.worlds().get(world),
                    dirtyBlocks.get(world), initialTicks);
                weight += delta.weight();
                changes.add(delta);
            }
            var player = before.playerTag().data();
            long playerChunk = chunkKey(new BlockPos(player.getDouble("x"), player.getDouble("y"), player.getDouble("z")));
            return new Frame(changes, before.playerTag(), before.player().getServerWorld(), playerChunk, weight);
        }

        boolean needsChunk(WorldServer world, long key, boolean includePlayer) {
            if (includePlayer && world == playerWorld && key == playerChunk) {
                return true;
            }
            for (WorldDelta delta : worlds) {
                if (delta.world() == world) {
                    return delta.chunks().containsKey(key);
                }
            }
            return false;
        }

        boolean touchesTerrain(Population work) {
            for (WorldDelta delta : worlds) {
                if (delta.world() == work.world) {
                    return delta.touchesTerrain(work.positions);
                }
            }
            return false;
        }
    }
}
