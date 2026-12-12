package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.History;
import timewalk.mixin.WorldServerAccess;
import timewalk.rewind.RewindFrame.BlockBefore;
import timewalk.rewind.RewindPlayback.Plan;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Budget;
import timewalk.rewind.RewindState.Checkpoint;
import timewalk.rewind.RewindState.Destination;
import timewalk.rewind.RewindState.StateTag;
import timewalk.rewind.RewindState.WorldSnapshot;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static timewalk.rewind.RewindState.CHUNK_CHANGED;
import static timewalk.rewind.RewindState.CHUNK_UNLOADED;
import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.TOPOLOGY;
import static timewalk.rewind.RewindState.chunkKey;
import static timewalk.rewind.RewindState.entityPosition;
import static timewalk.rewind.RewindState.tileAt;

public final class RewindEngine {
    private static final int MAX_BLOCKS_PER_FRAME = 16_384;
    private static final int PREPARE_FRAMES_PER_TICK = 8;
    private static final long PREPARE_NANOS_PER_TICK = 3_000_000L;
    private static final int MAX_DELAYED_UNLOADS = 256;
    private static final int MIB = 1 << 20;
    private static final String EMPTY = "timewalk.history.empty";

    private final TemporalServer state;
    private final History<RewindFrame> history = new History<>();
    private final Long2ObjectOpenHashMap<BlockBefore> blocks = new Long2ObjectOpenHashMap<>();
    private final RewindPlayback playback;
    private final Set<NextTickListEntry> initialTicks = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Chunk, Long> delayedUnloads = new IdentityHashMap<>();

    private final Long2ObjectOpenHashMap<Observation> observations = new Long2ObjectOpenHashMap<>();
    private WorldServer observedWorld;
    private Checkpoint baseline;
    private Preparation preparation;
    private Population population;
    private Budget streamingBudget;
    private boolean reportedFailure;
    private int retryTicks;
    private boolean validating;
    private boolean restoring;
    private boolean closed;
    private String reason = EMPTY;

    public RewindEngine(TemporalServer state) {
        this.state = state;
        playback = new RewindPlayback(state);
    }

    public boolean isRecording() {
        return baseline != null && !restoring && !state.mode().rewindSession();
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

    boolean isObserved(WorldServer world, BlockPos pos) {
        return isObserved(world, chunkKey(pos));
    }

    private boolean isObserved(WorldServer world, long key) {
        Observation observation = world == observedWorld ? observations.get(key) : null;
        return observation != null && RewindState.loadedChunk(world, key) == observation.chunk;
    }

    public boolean blocksLiveWrite(WorldServer world, BlockPos pos) {
        return state.mode().rewindSession() && !restoring && population == null && isObserved(world, pos);
    }

    public void boundary(String key) {
        if (!restoring) {
            reason = key;
            history.clear();
            baseline = null;
            preparation = null;
            clearFrameChanges();
        }
    }

    public void containerOpened(EntityPlayerMP player) {
        if (player.openContainer != player.inventoryContainer && !PlayerSnapshot.isLocalChest(player)) {
            boundary("timewalk.history.container");
        }
    }

    public void chunkSent(PlayerChunkMapEntry entry) {
        Chunk chunk = entry.getChunk();
        if (chunk == null) {
            return;
        }
        if (closed || state.mode().rewindSession() || chunk.getWorld() != observedWorld) {
            return;
        }
        EntityPlayerMP player = solePlayer();
        if (player != null && entry.containsPlayer(player)) {
            observe(chunk, System.nanoTime());
        }
    }

    private void refreshView(EntityPlayerMP player, long now) {
        WorldServer world = player.getServerWorld();
        if (world != observedWorld) {
            resetView();
            observedWorld = world;
        }
        var map = world.getPlayerChunkMap();
        int centerX = MathHelper.floor(player.posX) >> 4;
        int centerZ = MathHelper.floor(player.posZ) >> 4;
        int view = state.server().getPlayerList().getViewDistance();
        for (int x = centerX - view; x <= centerX + view; x++) {
            for (int z = centerZ - view; z <= centerZ + view; z++) {
                var entry = map.getEntry(x, z);
                if (entry != null && entry.isSentToPlayers() && entry.containsPlayer(player)) {
                    observe(entry.getChunk(), now);
                }
            }
        }
        observe(RewindState.loadedChunk(world, ChunkPos.asLong(centerX, centerZ)), now);
        for (var iterator = observations.long2ObjectEntrySet().fastIterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            Observation observation = entry.getValue();
            if (now - observation.lastSeen >= History.MAX_NANOS) {
                forgetChunk(observation.chunk, entry.getLongKey(), false);
                iterator.remove();
            }
        }
    }

    private void observe(Chunk chunk, long now) {
        if (closed || chunk == null || !chunk.isLoaded()) {
            return;
        }
        var world = (WorldServer) chunk.getWorld();
        long key = ChunkPos.asLong(chunk.x, chunk.z);
        Observation previous = observations.get(key);
        if (previous != null && previous.chunk == chunk) {
            previous.lastSeen = now;
            return;
        }
        if (previous != null) {
            forgetChunk(previous.chunk, key, true);
        }
        observations.put(key, new Observation(chunk, now));
        if (!isRecording()) {
            return;
        }
        WorldSnapshot before = baseline.snapshot();
        try {
            reserveStreamingChange();
            // The chunk's pre-existing resources become the initial state when the
            // first packet is sent. Loading them was not a gameplay action.
            for (var section : chunk.getEntityLists()) {
                for (Entity entity : section) {
                    if (RewindState.records(entity) && !before.entities().containsKey(entity.getUniqueID())) {
                        StateTag tag = RewindState.entityTag(entity);
                        streamingBudget.retain(tag.weight());
                        before.entities().putIfAbsent(entity.getUniqueID(), tag);
                    }
                }
            }
            for (TileEntity tile : chunk.getTileEntityMap().values()) {
                if (!tile.isInvalid()) {
                    StateTag tag = RewindState.tileTag(tile);
                    streamingBudget.retain(tag.weight());
                    before.tiles().put(tile.getPos().toLong(), tag);
                }
            }
            for (NextTickListEntry tick : pendingTicks(world)) {
                if (chunkKey(tick.position) == key) {
                    rememberInitialTick(tick);
                }
            }
            for (var event : BlockEvents.copy(world)) {
                if (chunkKey(event.getPosition()) == key) {
                    before.blockEvents().add(event);
                }
            }
            for (var update : state.pendingUpdates(world)) {
                if (RewindState.updateChunk(world, update) == key) {
                    if (!(update instanceof DeferredUpdate.Neighbor)) {
                        throw new Boundary("timewalk.history.unsupported");
                    }
                    before.deferred().add(update);
                }
            }
        } catch (Boundary invalid) {
            boundary(invalid.key);
        } catch (RuntimeException failure) {
            captureFailure(failure);
        }
    }

    public void chunkUnloaded(Chunk chunk) {
        if (chunk.getWorld() != observedWorld) {
            return;
        }
        long key = ChunkPos.asLong(chunk.x, chunk.z);
        Observation observation = observations.get(key);
        if (observation != null && observation.chunk == chunk) {
            observations.remove(key);
            forgetChunk(chunk, key, true);
        }
    }

    private void forgetChunk(Chunk chunk, long key, boolean unloaded) {
        WorldServer world = (WorldServer) chunk.getWorld();
        delayedUnloads.remove(chunk);
        boolean includePlayer = !TimeWalkConfig.rewind.temporalImmunity;
        if (history.discardThroughNewestMatch(frame -> frame.needsChunk(world, key, includePlayer)) && !available()) {
            reason = CHUNK_UNLOADED;
        }
        if (!isRecording()) {
            return;
        }
        WorldSnapshot before = baseline.snapshot();
        if (unloaded) {
            try {
                if (blocks.keySet().longStream().anyMatch(pos -> chunkKey(BlockPos.fromLong(pos)) == key)
                    || !canForgetChunk(chunk, before, key)) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            } catch (Boundary invalid) {
                boundary(invalid.key);
                return;
            } catch (RuntimeException failure) {
                captureFailure(failure);
                return;
            }
            TimeWalk.LOG.debug("Rewind released observed chunk {},{} in dimension {}", chunk.x, chunk.z,
                world.provider.getDimension());
        }
        blocks.keySet().removeIf((long pos) -> chunkKey(BlockPos.fromLong(pos)) == key);
        before.entities().values().removeIf(tag -> chunkKey(entityPosition(tag)) == key);
        before.tiles().keySet().removeIf((long pos) -> chunkKey(BlockPos.fromLong(pos)) == key);
        before.scheduled().removeIf(tick -> chunkKey(tick.position) == key);
        before.blockEvents().removeIf(event -> chunkKey(event.getPosition()) == key);
        before.deferred().removeIf(update -> RewindState.updateChunk(world, update) == key);
    }

    private boolean canForgetChunk(Chunk chunk, WorldSnapshot before, long key) {
        Set<UUID> found = new HashSet<>();
        for (var section : chunk.getEntityLists()) {
            for (Entity entity : section) {
                if (RewindState.records(entity)) {
                    UUID id = entity.getUniqueID();
                    found.add(id);
                    if (!RewindState.entityTag(entity).equals(before.entities().get(id))) {
                        return false;
                    }
                }
            }
        }
        for (var entry : before.entities().entrySet()) {
            if (chunkKey(entityPosition(entry.getValue())) == key && !found.contains(entry.getKey())) {
                return false;
            }
        }
        for (TileEntity tile : chunk.getTileEntityMap().values()) {
            if (!tile.isInvalid() && !RewindState.tileTag(tile).equals(before.tiles().get(tile.getPos().toLong()))) {
                return false;
            }
        }
        for (long pos : before.tiles().keySet()) {
            BlockPos block = BlockPos.fromLong(pos);
            if (chunkKey(block) == key && !chunk.getTileEntityMap().containsKey(block)) {
                return false;
            }
        }
        Set<NextTickListEntry> expected = Collections.newSetFromMap(new IdentityHashMap<>());
        for (NextTickListEntry tick : before.scheduled()) {
            if (chunkKey(tick.position) == key) {
                expected.add(tick);
            }
        }
        for (NextTickListEntry tick : pendingTicks((WorldServer) chunk.getWorld())) {
            if (chunkKey(tick.position) == key && !expected.remove(tick) && !initialTicks.contains(tick)) {
                return false;
            }
        }
        return expected.isEmpty();
    }

    public void resetView() {
        boundary(TOPOLOGY);
        observedWorld = null;
        observations.clear();
        delayedUnloads.clear();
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
        if (!available() || world != observedWorld || !observations.containsKey(ChunkPos.asLong(chunk.x, chunk.z))) {
            return false;
        }
        Long since = delayedUnloads.get(chunk);
        if (since == null && delayedUnloads.size() >= MAX_DELAYED_UNLOADS) {
            return false;
        }
        long now = System.nanoTime();
        if (!state.mode().rewindSession()) {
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
        if (world == observedWorld) {
            resetView();
        }
    }

    public void populateChunk(Chunk chunk, Runnable populate) {
        if (chunk.isTerrainPopulated() || chunk.getWorld() != observedWorld
            || !isRecording() && !state.mode().rewindSession()) {
            state.serviceChunks(populate);
            return;
        }
        var world = (WorldServer) chunk.getWorld();
        Population previous = population;
        if (previous != null && previous.world == world) {
            state.serviceChunks(populate);
            return;
        }
        Population work = new Population(world);
        try {
            reserveStreamingChange();
            for (NextTickListEntry tick : pendingTicks(world)) {
                if (isObserved(world, tick.position)) {
                    streamingBudget.retain(48);
                    work.ticksBefore.add(tick);
                }
            }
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
        } catch (RuntimeException failure) {
            captureFailure(failure);
        }
    }

    private void finishPopulation(Population work) {
        var scheduled = pendingTicks(work.world);
        WorldSnapshot old = isRecording() ? baseline.snapshot() : null;
        Set<NextTickListEntry> added = new HashSet<>();
        for (NextTickListEntry tick : scheduled) {
            if (isObserved(work.world, tick.position) && !work.ticksBefore.contains(tick)) {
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
        if (!work.positions.isEmpty() && history.discardThroughNewestMatch(frame ->
            frame.delta().world() == work.world && frame.delta().touchesTerrain(work.positions)) && !available()) {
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
        if (!isObserved(world, pos)) {
            return;
        }
        if (population != null && population.world == world) {
            trackTerrainWrite(world, pos, oldState, newState);
            return;
        }
        if (!isRecording()) {
            return;
        }
        if (state.isServicingChunks() && !chunk.isTerrainPopulated()) {
            return;
        }
        long key = pos.toLong();
        if (blocks.containsKey(key)) {
            return;
        }
        if (!RewindState.registered(oldState.getBlock()) || !RewindState.registered(newState.getBlock())) {
            boundary(RewindState.MODDED_BLOCK);
        } else if (blocks.size() >= MAX_BLOCKS_PER_FRAME || baseline.world() != world) {
            boundary("timewalk.history.budget");
        } else {
            blocks.put(key, new BlockBefore(oldState, ((ChunkHistoryAccess) chunk).timewalk$terrainIdentity()));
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
            if (blocks.containsKey(key)) {
                throw new Boundary(CHUNK_CHANGED);
            }
            if ((oldState.getBlock().hasTileEntity(oldState) || newState.getBlock().hasTileEntity(newState))
                && population.tiles.add(key)) {
                WorldSnapshot before = baseline.snapshot();
                if (before == null || !Objects.equals(before.tiles().get(key), tileAt(world, pos))) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            }
        } catch (Boundary invalid) {
            population.tracking = false;
            boundary(invalid.key);
        } catch (RuntimeException failure) {
            population.tracking = false;
            captureFailure(failure);
        }
    }

    private enum Capture { TICK, FLUSH, BASELINE }

    public void record() {
        if (retryTicks > 0) {
            retryTicks--;
            return;
        }
        record(System.nanoTime(), Capture.TICK);
    }

    private void record(long now, Capture capture) {
        if (closed) {
            return;
        }
        EntityPlayerMP player = solePlayer();
        if (player == null) {
            if (baseline != null || available()) {
                resetView();
                reason = "timewalk.history.session";
            }
            return;
        }
        long budget = (long) TimeWalkConfig.rewind.historyMiB * MIB;
        try {
            refreshView(player, now);
            if (closed) {
                return;
            }
            Checkpoint next = Checkpoint.capture(state, player, key -> isObserved(observedWorld, key), new Budget(budget / 8), baseline);
            if (capture != Capture.BASELINE && baseline != null) {
                if (next.player() != baseline.player() || next.world() != baseline.world()) {
                    boundary(TOPOLOGY);
                } else {
                    reconcileEntityScope(observedWorld, baseline.snapshot(), next.snapshot());
                    RewindFrame frame = RewindFrame.between(baseline, next, blocks, initialTicks);
                    // A click between ticks must not create a playable but empty frame.
                    if (capture == Capture.TICK || frame.hasChanges(next.playerTag())) {
                        reason = history.add(frame, now, frame.weight(), budget * 3 / 4)
                            ? EMPTY : "timewalk.history.budget";
                    }
                }
            }
            reportedFailure = false;
            retryTicks = 0;
            baseline = next;
            clearFrameChanges();
        } catch (Boundary boundary) {
            boundary(boundary.key);
        } catch (RuntimeException failure) {
            captureFailure(failure);
        }
    }

    private void captureFailure(RuntimeException failure) {
        boundary("timewalk.history.unsupported");
        retryTicks = 20;
        if (!reportedFailure) {
            reportedFailure = true;
            TimeWalk.LOG.warn("TimeWalk discarded an incomplete snapshot. Retrying in one second", failure);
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
        record(now, Capture.FLUSH);
        history.expire(now);
        TimeWalk.LOG.debug("Rewind requested with {} recorded frames ({})", history.size(), reason);
        if (!available()) {
            return false;
        }
        baseline = null;
        preparation = new Preparation(history.newestFirst());
        return true;
    }

    public boolean prepareBatch() {
        Preparation work = preparation;
        if (work == null) {
            return true;
        }
        int limit = Math.min(history.size(), work.checked + PREPARE_FRAMES_PER_TICK);
        long deadline = System.nanoTime() + PREPARE_NANOS_PER_TICK;
        try {
            while (work.checked < limit) {
                work.projection.rewind(work.frames.get(work.checked).delta());
                work.checked++;
                if (System.nanoTime() - deadline >= 0) {
                    break;
                }
            }
        } catch (Boundary invalid) {
            history.keepNewest(work.checked);
            reason = invalid.key;
        } catch (RuntimeException failure) {
            captureFailure(failure);
            return true;
        }
        if (work.checked < history.size()) {
            return false;
        }
        preparation = null;
        TimeWalk.LOG.debug("Rewind prepared {} complete frames ({})", history.size(), reason);
        return true;
    }

    public boolean step(EntityPlayerMP player, boolean immune) {
        RewindFrame frame = history.newest();
        if (frame == null) {
            return false;
        }
        Plan reverse;
        StateTag currentPlayer;
        validating = true;
        try {
            reverse = playback.prepare(frame, player, immune, true, null);
            currentPlayer = PlayerSnapshot.capture(player, null);
        } catch (Boundary invalid) {
            boundary(invalid.key);
            return false;
        } catch (RuntimeException failure) {
            captureFailure(failure);
            return false;
        } finally {
            validating = false;
        }
        Destination currentPosition = new Destination(player.posX, player.posY, player.posZ);
        RuntimeException failure = null;
        restoring = true;
        try {
            playback.apply(frame, reverse, player, frame.playerBefore(), currentPlayer, immune, true);
            history.removeNewest();
        } catch (RuntimeException original) {
            failure = original;
            try {
                Plan rollback = playback.prepare(frame, player, immune, false, currentPosition);
                playback.apply(frame, rollback, player, currentPlayer, null, immune, false);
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
        preparation = null;
        baseline = null;
        clearFrameChanges();
        record(System.nanoTime(), Capture.BASELINE);
    }

    public void close() {
        closed = true;
        resetView();
        reason = "timewalk.history.unsupported";
    }

    EntityPlayerMP solePlayer() {
        var players = state.server().getPlayerList().getPlayers();
        return state.server().isDedicatedServer() || players.size() != 1 ? null : players.getFirst();
    }

    private void reconcileEntityScope(WorldServer world, WorldSnapshot before, WorldSnapshot after) {
        Set<UUID> leaving = new HashSet<>();
        for (UUID id : before.entities().keySet()) {
            if (!after.entities().containsKey(id) && after.loadedEntities().contains(id)) {
                leaving.add(id);
            }
        }
        if (!leaving.isEmpty()) {
            history.discardThroughNewestMatch(frame -> frame.delta().world() == world
                && !Collections.disjoint(leaving, frame.delta().entities().keySet()));
            before.entities().keySet().removeAll(leaving);
        }
        after.entities().forEach((id, tag) -> {
            if (before.loadedEntities().contains(id)) {
                before.entities().putIfAbsent(id, tag);
            }
        });
    }

    private void clearFrameChanges() {
        blocks.clear();
        initialTicks.clear();
        streamingBudget = null;
    }

    private final class Preparation {
        final List<RewindFrame> frames;
        final RewindPlayback.Projection projection = playback.new Projection();
        int checked;

        Preparation(List<RewindFrame> frames) {
            this.frames = frames;
        }
    }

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

    private static final class Observation {
        final Chunk chunk;
        long lastSeen;

        Observation(Chunk chunk, long lastSeen) {
            this.chunk = chunk;
            this.lastSeen = lastSeen;
        }
    }
}
