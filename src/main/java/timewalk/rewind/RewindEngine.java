package timewalk.rewind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.block.BlockEventData;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.Loader;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.History;
import timewalk.engine.TemporalMode;
import timewalk.net.TemporalNetwork;
import timewalk.rewind.RewindState.Boundary;
import timewalk.rewind.RewindState.Budget;
import timewalk.rewind.RewindState.Checkpoint;
import timewalk.rewind.RewindState.Destination;
import timewalk.rewind.RewindState.PlayerSnapshot;
import timewalk.rewind.RewindState.ScheduledDelta;
import timewalk.rewind.RewindState.StateTag;
import timewalk.rewind.RewindState.WorldSnapshot;
import timewalk.world.DeferredUpdate;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class RewindEngine {
    private static final Set<String> AUDITED_MOD_IDS = Set.of("minecraft", "mcp", "fml", "forge",
        "cleanroom", "cleanroomloader", "cleanmix", "mixinbooter", "configanytime", "timewalk");
    private static final int MAX_BLOCKS_PER_FRAME = 16_384;
    private static final int MIB = 1 << 20;
    private static final String EMPTY = "timewalk.history.empty";
    private static final String TOPOLOGY = "timewalk.history.topology";

    private final TemporalServer state;
    private final History<Frame> history = new History<>();
    private final Map<WorldServer, Long2ObjectOpenHashMap<IBlockState>> blocks = new IdentityHashMap<>();
    private final boolean auditedMods;

    private Checkpoint baseline;
    private int blockCount;
    private boolean restoring;
    private boolean closed;
    private String reason = EMPTY;

    public RewindEngine(TemporalServer state) {
        this.state = state;
        auditedMods = Loader.instance().getActiveModList().stream()
            .allMatch(mod -> AUDITED_MOD_IDS.contains(mod.getModId().toLowerCase(java.util.Locale.ROOT)));
    }

    public boolean isRecording() {
        return baseline != null && !restoring && state.mode() != TemporalMode.REWINDING;
    }

    public boolean isRestoring() {
        return restoring;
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
            clearBlocks();
        }
    }

    public void blockChanged(WorldServer world, BlockPos pos, IBlockState oldState) {
        if (!isRecording()) {
            return;
        }
        if (blockCount >= MAX_BLOCKS_PER_FRAME || !baseline.worlds().containsKey(world)) {
            boundary("timewalk.history.budget");
            return;
        }
        if (blocks.computeIfAbsent(world, ignored -> new Long2ObjectOpenHashMap<>())
            .putIfAbsent(pos.toLong(), oldState) == null) {
            blockCount++;
        }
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
                    Frame frame = Frame.between(baseline, next, blocks);
                    if (history.add(frame, now, frame.weight(), budget * 3 / 4)) {
                        reason = EMPTY;
                    } else {
                        reason = "timewalk.history.budget";
                    }
                }
            }
            baseline = next;
            clearBlocks();
        } catch (Boundary boundary) {
            boundary(boundary.key);
        } catch (RuntimeException failure) {
            close();
            reason = "timewalk.history.unsupported";
            TimeWalk.LOG.error("TimeWalk disabled rewind after a state capture failed", failure);
        }
    }

    public boolean begin(EntityPlayerMP player) {
        if (state.server().isDedicatedServer() || state.server().getCurrentPlayerCount() != 1) {
            reason = "timewalk.history.session";
            return false;
        }
        if (!auditedMods) {
            reason = "timewalk.history.mods";
            return false;
        }
        if (player.isRiding() || player.isBeingRidden() || player.isPlayerSleeping()) {
            reason = "timewalk.history.mount";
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
        }
        Destination currentPosition = new Destination(player.posX, player.posY, player.posZ);
        RuntimeException failure = null;
        restoring = true;
        try {
            apply(frame, reverse, player, frame.playerBefore(), immune, true);
            history.removeNewest();
        } catch (RuntimeException original) {
            failure = original;
            try {
                Plan rollback = prepare(frame, player, immune, false, currentPosition);
                apply(frame, rollback, player, currentPlayer, immune, false);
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
        clearBlocks();
        record(System.nanoTime(), false);
    }

    public void close() {
        closed = true;
        boundary("timewalk.history.unsupported");
    }

    private EntityPlayerMP solePlayer() {
        if (state.server().isDedicatedServer() || !auditedMods || state.server().getPlayerList().getPlayers().size() != 1) {
            return null;
        }
        return state.server().getPlayerList().getPlayers().getFirst();
    }

    private List<WorldServer> worlds() {
        return Arrays.stream(DimensionManager.getWorlds())
            .filter(world -> world.getMinecraftServer() == state.server())
            .sorted(Comparator.comparingInt(world -> world.provider.getDimension())).toList();
    }

    private void clearBlocks() {
        blocks.clear();
        blockCount = 0;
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
            for (var entry : delta.blocks().long2ObjectEntrySet()) {
                BlockPos pos = BlockPos.fromLong(entry.getLongKey());
                if (!world.isBlockLoaded(pos)
                    || (reverse && world.getBlockState(pos) != entry.getValue().after())) {
                    throw new Boundary(TOPOLOGY);
                }
            }
            for (long position : delta.tiles().keySet()) {
                if (!world.isBlockLoaded(BlockPos.fromLong(position))) {
                    throw new Boundary(TOPOLOGY);
                }
            }
            Map<UUID, Entity> newEntities = new LinkedHashMap<>();
            for (var change : delta.entities().entrySet()) {
                UUID id = change.getKey();
                StateTag target = change.getValue().side(reverse);
                Entity existing = world.getEntityFromUuid(id);
                if (reverse && (existing == null) != (change.getValue().after() == null)) {
                    throw new Boundary(TOPOLOGY);
                }
                if (target == null) {
                    continue;
                }
                var coordinates = target.data().getTagList("Pos", 6);
                if (coordinates.tagCount() != 3 || !world.isBlockLoaded(new BlockPos(coordinates.getDoubleAt(0),
                    coordinates.getDoubleAt(1), coordinates.getDoubleAt(2)))) {
                    throw new Boundary(TOPOLOGY);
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

    private void apply(Frame frame, Plan plan, EntityPlayerMP player, StateTag playerState, boolean immune, boolean reverse) {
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
                if (tag == null) {
                    if (entity != null) {
                        world.removeEntityDangerously(entity);
                    }
                    continue;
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
                poses.add(new TemporalNetwork.Pose(entity));
            }
            delta.scheduled().apply(world, reverse);
            BlockEvents.replace(world, delta.blockEvents().side(reverse));
            state.setDeferred(world, delta.deferred().side(reverse));
            delta.clock().side(reverse).apply(world);
            TemporalNetwork.sendMotion(world, poses);
        }
        PlayerSnapshot.apply(player, playerState, immune, plan.destination());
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

    private record Change<T>(T before, T after) {
        T side(boolean reverse) {
            return reverse ? before : after;
        }
    }

    private record WorldDelta(WorldServer world, Change<RewindState.Clock> clock,
                              Long2ObjectOpenHashMap<Change<IBlockState>> blocks,
                              Map<UUID, Change<StateTag>> entities, Long2ObjectOpenHashMap<Change<StateTag>> tiles,
                              ScheduledDelta scheduled, Change<List<BlockEventData>> blockEvents,
                              Change<List<DeferredUpdate>> deferred) {
        static WorldDelta between(WorldServer world, WorldSnapshot before, WorldSnapshot after,
                                  Long2ObjectOpenHashMap<IBlockState> dirtyBlocks) {
            var changedBlocks = new Long2ObjectOpenHashMap<Change<IBlockState>>();
            if (dirtyBlocks != null) {
                for (var entry : dirtyBlocks.long2ObjectEntrySet()) {
                    BlockPos pos = BlockPos.fromLong(entry.getLongKey());
                    if (!world.isBlockLoaded(pos)) {
                        throw new Boundary(TOPOLOGY);
                    }
                    IBlockState next = world.getBlockState(pos);
                    if (entry.getValue() != next) {
                        changedBlocks.put(entry.getLongKey(), new Change<>(entry.getValue(), next));
                    }
                }
            }
            Map<UUID, Change<StateTag>> entities = new LinkedHashMap<>();
            before.entities().forEach((id, old) -> {
                StateTag next = after.entities().get(id);
                if (!old.equals(next)) {
                    entities.put(id, new Change<>(old, next));
                }
            });
            after.entities().forEach((id, next) -> {
                if (!before.entities().containsKey(id)) {
                    entities.put(id, new Change<>(null, next));
                }
            });
            var tiles = new Long2ObjectOpenHashMap<Change<StateTag>>();
            for (var entry : before.tiles().long2ObjectEntrySet()) {
                StateTag next = after.tiles().get(entry.getLongKey());
                if (!entry.getValue().equals(next)) {
                    tiles.put(entry.getLongKey(), new Change<>(entry.getValue(), next));
                }
            }
            for (var entry : after.tiles().long2ObjectEntrySet()) {
                if (!before.tiles().containsKey(entry.getLongKey())) {
                    tiles.put(entry.getLongKey(), new Change<>(null, entry.getValue()));
                }
            }
            return new WorldDelta(world, new Change<>(before.clock(), after.clock()), changedBlocks, entities, tiles,
                ScheduledDelta.between(before.scheduled(), after.scheduled()),
                new Change<>(before.blockEvents(), after.blockEvents()), new Change<>(before.deferred(), after.deferred()));
        }

        long weight() {
            long bytes = 512 + 96L * blocks.size() + scheduled.weight() + 80L * (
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

    private record Frame(List<WorldDelta> worlds, StateTag playerBefore, long weight) {
        static Frame between(Checkpoint before, Checkpoint after,
                             Map<WorldServer, Long2ObjectOpenHashMap<IBlockState>> dirtyBlocks) {
            List<WorldDelta> changes = new ArrayList<>();
            long weight = 128 + before.playerTag().weight();
            for (var entry : before.worlds().entrySet()) {
                WorldServer world = entry.getKey();
                WorldDelta delta = WorldDelta.between(world, entry.getValue(), after.worlds().get(world),
                    dirtyBlocks.get(world));
                weight += delta.weight();
                changes.add(delta);
            }
            return new Frame(changes, before.playerTag(), weight);
        }
    }
}
