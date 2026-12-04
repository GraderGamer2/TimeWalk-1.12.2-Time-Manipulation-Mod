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
import net.minecraft.server.management.PlayerChunkMapEntry;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.History;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

import static timewalk.rewind.RewindState.MOUNT;
import static timewalk.rewind.RewindState.chunkKey;

public final class RewindEngine {
    private static final int MAX_BLOCKS_PER_FRAME = 16_384;
    private static final int PREPARE_FRAMES_PER_TICK = 8;
    private static final long PREPARE_NANOS_PER_TICK = 3_000_000L;
    private static final int MAX_DELAYED_UNLOADS = 256;
    private static final int MIB = 1 << 20;
    private static final String EMPTY = "timewalk.history.empty";
    private static final String TOPOLOGY = "timewalk.history.topology";
    private static final String CHUNK_CHANGED = "timewalk.history.chunk_changed";
    private static final String CHUNK_UNLOADED = "timewalk.history.chunk_unloaded";

    private final TemporalServer state;
    private final History<Frame> history = new History<>();
    private final Map<WorldServer, Long2ObjectOpenHashMap<BlockBefore>> blocks = new IdentityHashMap<>();
    private final Set<NextTickListEntry> initialTicks = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Chunk, Long> delayedUnloads = new IdentityHashMap<>();

    private final Long2ObjectOpenHashMap<Observation> observations = new Long2ObjectOpenHashMap<>();
    private WorldServer observedWorld;
    private Checkpoint baseline;
    private Preparation preparation;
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

    private boolean isObserved(WorldServer world, BlockPos pos) {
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
        WorldSnapshot before = baseline.worlds().get(world);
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
            before.blockEvents().addAll(BlockEvents.copy(world).stream()
                .filter(event -> chunkKey(event.getPosition()) == key).toList());
            before.deferred().addAll(state.deferred(world).stream()
                .filter(update -> RewindState.updateChunk(world, update) == key).toList());
        } catch (Boundary invalid) {
            boundary(invalid.key);
        } catch (RuntimeException failure) {
            close();
            TimeWalk.LOG.error("TimeWalk disabled rewind after visible chunk state capture failed", failure);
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
        WorldSnapshot before = baseline.worlds().get(world);
        var dirty = blocks.get(world);
        if (unloaded) {
            try {
                if (dirty != null && dirty.keySet().longStream().anyMatch(pos -> chunkKey(BlockPos.fromLong(pos)) == key)
                    || !canForgetChunk(chunk, before, key)) {
                    throw new Boundary(CHUNK_CHANGED);
                }
            } catch (Boundary invalid) {
                boundary(invalid.key);
                return;
            } catch (RuntimeException failure) {
                close();
                TimeWalk.LOG.error("TimeWalk disabled rewind after observed chunk unload failed", failure);
                return;
            }
            TimeWalk.LOG.debug("Rewind released observed chunk {},{} in dimension {}", chunk.x, chunk.z,
                world.provider.getDimension());
        }
        if (dirty != null) {
            dirty.keySet().removeIf((long pos) -> chunkKey(BlockPos.fromLong(pos)) == key);
        }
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
        }
    }

    private void finishPopulation(Population work) {
        var scheduled = pendingTicks(work.world);
        WorldSnapshot old = isRecording() ? baseline.worlds().get(work.world) : null;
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
            Checkpoint next = Checkpoint.capture(state, player, key -> isObserved(observedWorld, key), new Budget(budget / 8));
            if (append && baseline != null) {
                if (next.player() != baseline.player() || !next.worlds().keySet().equals(baseline.worlds().keySet())) {
                    boundary(TOPOLOGY);
                } else {
                    reconcileEntityScope(observedWorld, baseline.worlds().get(observedWorld), next.worlds().get(observedWorld));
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
                for (WorldDelta delta : work.frames.get(work.checked).worlds()) {
                    validateChunks(delta);
                    work.projection.rewind(delta);
                }
                work.checked++;
                if (System.nanoTime() - deadline >= 0) {
                    break;
                }
            }
        } catch (Boundary invalid) {
            history.keepNewest(work.checked);
            reason = invalid.key;
        } catch (RuntimeException failure) {
            close();
            TimeWalk.LOG.error("TimeWalk disabled rewind after preparation failed", failure);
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
        preparation = null;
        baseline = null;
        clearFrameChanges();
        record(System.nanoTime(), false);
    }

    public void close() {
        closed = true;
        resetView();
        reason = "timewalk.history.unsupported";
    }

    private EntityPlayerMP solePlayer() {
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
            history.discardThroughNewestMatch(frame -> frame.worlds().stream()
                .anyMatch(delta -> delta.world() == world && leaving.stream().anyMatch(delta.entities()::containsKey)));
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
        blockCount = 0;
        initialTicks.clear();
        streamingBudget = null;
    }

    private Plan prepare(Frame frame, EntityPlayerMP player, boolean immune, boolean reverse, Destination fallback) {
        if (solePlayer() != player || player.openContainer != player.inventoryContainer) {
            throw new Boundary(TOPOLOGY);
        }
        if (player.getServerWorld() != frame.playerWorld()) {
            throw new Boundary(TOPOLOGY);
        }
        Map<WorldDelta, Map<UUID, Entity>> created = new IdentityHashMap<>();
        WorldDelta playerWorld = null;
        for (WorldDelta delta : frame.worlds()) {
            WorldServer world = delta.world();
            if (world == player.world) {
                playerWorld = delta;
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
                var data = tag.data();
                // Vanilla normalizes yaw and pitch on an NBT read. Keep the exact
                // recorded angles so another rewind can cross the same frame.
                var rotation = data.getTagList("Rotation", 5);
                entity.rotationYaw = rotation.getFloatAt(0);
                entity.rotationPitch = rotation.getFloatAt(1);
                entity.ticksExisted = data.getInteger("TimeWalkTicks");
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

    private final class Preparation {
        final List<Frame> frames;
        final Projection projection = new Projection();
        int checked;

        Preparation(List<Frame> frames) {
            this.frames = frames;
        }
    }

    /** Validates consecutive frames without mutating the live world. One dimension is recorded at a time. */
    private final class Projection {
        private final Long2ObjectOpenHashMap<IBlockState> blocks = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<StateTag> tiles = new Long2ObjectOpenHashMap<>();
        private final Map<UUID, StateTag> entities = new HashMap<>();
        private Map<NextTickListEntry, NextTickListEntry> ticks;
        private List<BlockEventData> blockEvents;
        private List<DeferredUpdate> deferred;

        void rewind(WorldDelta delta) {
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
                for (NextTickListEntry tick : pendingTicks(world)) {
                    if (isObserved(world, tick.position)) {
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

    private record BlockBefore(IBlockState state, Object terrain) {}

    private record Change<T>(T before, T after) {
        T side(boolean reverse) {
            return reverse ? before : after;
        }
    }

    private record QueueChange<T>(List<T> before, List<T> after, LongSet positions, ToLongFunction<T> positionOf) {
        static <T> QueueChange<T> between(List<T> before, List<T> after, ToLongFunction<T> positionOf) {
            var positions = new LongOpenHashSet();
            if (before.equals(after)) {
                return new QueueChange<>(List.of(), List.of(), positions, positionOf);
            }
            Stream.concat(before.stream(), after.stream()).forEach(update -> positions.add(positionOf.applyAsLong(update)));
            return new QueueChange<>(List.copyOf(before), List.copyOf(after), positions, positionOf);
        }

        boolean differs() {
            return !positions.isEmpty();
        }

        boolean matchesAfter(List<T> current) {
            return !differs() || after.equals(current.stream().filter(this::contains).toList());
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
                              ScheduledDelta scheduled, QueueChange<BlockEventData> blockEvents,
                              QueueChange<DeferredUpdate> deferred) {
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
            var events = QueueChange.between(before.blockEvents(), after.blockEvents(), event -> event.getPosition().toLong());
            var deferred = QueueChange.between(before.deferred(), after.deferred(), update ->
                update instanceof DeferredUpdate.Neighbor neighbor ? neighbor.position().toLong() : Long.MIN_VALUE);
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
