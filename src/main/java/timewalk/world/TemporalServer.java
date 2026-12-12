package timewalk.world;

import net.minecraft.entity.Entity;
import net.minecraft.entity.IProjectile;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityFireball;
import net.minecraft.entity.projectile.EntityThrowable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.FMLCommonHandler;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.PlayerClock;
import timewalk.engine.SimulationClock;
import timewalk.engine.TemporalMode;
import timewalk.item.TemporalWatch;
import timewalk.item.WatchAction;
import timewalk.item.WatchSelection;
import timewalk.net.TemporalNetwork;
import timewalk.rewind.RewindEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TemporalServer {
    private static final int REWIND_SETTLE_TICKS = 8;
    private static final int QUEUE_LIMIT = 16_384;

    private final MinecraftServer server;
    private final SimulationClock clock = new SimulationClock();
    private final RewindEngine rewind;
    private final Map<WorldServer, ArrayDeque<DeferredUpdate>> deferred = new IdentityHashMap<>();
    private final Map<Entity, Integer> projectiles = new IdentityHashMap<>();

    private TemporalMode mode = TemporalMode.NORMAL;
    private int activeSpeed = 100;
    private EntityPlayerMP owner;
    private int worldSteps = 1;
    private boolean extraWorldStep;
    private long realTick;
    private long activeSince;
    private int stopSecondsRemaining = -1;
    private int deferredCount;
    private boolean applyingDeferred;
    private boolean servicingChunks;

    public TemporalServer(MinecraftServer server) {
        this.server = server;
        rewind = new RewindEngine(this);
    }

    public MinecraftServer server() {
        return server;
    }

    public RewindEngine rewind() {
        return rewind;
    }

    public TemporalMode mode() {
        return mode;
    }

    public boolean worldStep() {
        return worldSteps > 0;
    }

    public boolean isExtraWorldStep() {
        return extraWorldStep;
    }

    public void serviceChunks(Runnable service) {
        boolean wasServicing = servicingChunks;
        servicingChunks = true;
        try {
            service.run();
        } finally {
            servicingChunks = wasServicing;
        }
    }

    public boolean isServicingChunks() {
        return servicingChunks;
    }

    public void runExtraWorldStep(WorldServer world, FMLCommonHandler handler) {
        if (worldSteps < 2 || extraWorldStep || DimensionManager.getWorld(world.provider.getDimension()) != world) {
            return;
        }
        extraWorldStep = true;
        try {
            handler.onPreWorldTick(world);
            world.tick();
            world.updateEntities();
            handler.onPostWorldTick(world);
        } finally {
            extraWorldStep = false;
        }
    }

    public boolean exempt(Entity entity) {
        if (owner == null) {
            return false;
        }
        boolean ownerExempt = switch (mode) {
            case STOPPED -> true;
            case SLOWED -> TimeWalkConfig.slow.temporalImmunity;
            case REWINDING -> TimeWalkConfig.rewind.temporalImmunity;
            case NORMAL, ACCELERATED, PREPARING_REWIND -> false;
        };
        return ownerExempt && (entity == owner || (mode != TemporalMode.REWINDING
            && entity.isBeingRidden() && owner.getLowestRidingEntity() == entity));
    }

    public boolean canSimulate(Entity entity) {
        if (extraWorldStep && PlayerClock.includes(entity)) {
            return false;
        }
        return worldStep() || exempt(entity) || projectiles.containsKey(entity);
    }

    public boolean blocksInteraction(EntityPlayerMP player) {
        return mode.rewindSession() || (mode == TemporalMode.STOPPED && player != owner);
    }

    public void onTickStart() {
        realTick++;
        if (owner != null && (!owner.isEntityAlive() || owner.hasDisconnected()
            || server.getPlayerList().getPlayerByUUID(owner.getUniqueID()) != owner)) {
            resume();
        }
        if (mode == TemporalMode.STOPPED) {
            int seconds = stopSecondsLeft();
            if (seconds == 0) {
                resume();
            } else if (seconds != stopSecondsRemaining) {
                stopSecondsRemaining = seconds;
                syncAll();
            }
        }
        if (mode == TemporalMode.REWINDING && !rewind.available()) {
            resume();
        }

        worldSteps = switch (mode) {
            case NORMAL -> 1;
            case SLOWED, ACCELERATED -> clock.advance(activeSpeed);
            case STOPPED, PREPARING_REWIND, REWINDING -> 0;
        };

        if (mode == TemporalMode.PREPARING_REWIND) {
            boolean ready = rewind.prepareBatch();
            if (!rewind.available()) {
                EntityPlayerMP previousOwner = owner;
                String reason = rewind.reason();
                resume();
                show(previousOwner, reason);
            } else if (ready && realTick - activeSince >= REWIND_SETTLE_TICKS) {
                mode = TemporalMode.REWINDING;
                syncAll();
            }
            return;
        }

        if (mode == TemporalMode.REWINDING && !rewind.step(owner, TimeWalkConfig.rewind.temporalImmunity)) {
            EntityPlayerMP previousOwner = owner;
            String reason = rewind.reason();
            TimeWalk.LOG.debug("Rewind playback stopped ({})", reason);
            resume();
            show(previousOwner, reason);
        }

        projectiles.entrySet().removeIf(entry -> entry.getKey().isDead
            || entry.getKey().ticksExisted >= entry.getValue());
    }

    public void onTickEnd() {
        if (mode == TemporalMode.STOPPED && !projectiles.isEmpty()) {
            Map<WorldServer, List<TemporalNetwork.Pose>> byWorld = new IdentityHashMap<>();
            for (Entity projectile : projectiles.keySet()) {
                if (!projectile.isDead && projectile.world instanceof WorldServer world) {
                    byWorld.computeIfAbsent(world, ignored -> new ArrayList<>()).add(new TemporalNetwork.Pose(projectile));
                }
            }
            byWorld.forEach(TemporalNetwork::sendMotion);
        }
        if (!mode.rewindSession()) {
            rewind.record();
        }
    }

    public boolean authorized(EntityPlayerMP player) {
        return server.isDedicatedServer()
            ? TimeWalkConfig.server.allowOperators && player.canUseCommand(2, "timewalk")
            : player.getName().equals(server.getServerOwner());
    }

    public void request(EntityPlayerMP player, TemporalMode target) {
        if (canControl(player)) {
            apply(player, target, WatchSelection.read(player).speedFor(target));
        }
    }

    public void useWatch(EntityPlayerMP player, WatchAction action) {
        if (!player.isEntityAlive() || player.hasDisconnected() || player.isSpectator() || !TemporalWatch.isReadyToUse(player)) {
            return;
        }
        WatchSelection selection = WatchSelection.read(player);
        switch (action) {
            case SELECT_ABILITY -> updateSelection(player, selection.nextAbility());
            case CHANGE_MULTIPLIER -> {
                WatchSelection updated = selection.nextMultiplier();
                if (updated != selection) {
                    updateSelection(player, updated);
                }
            }
            case ACTIVATE -> {
                if (canControl(player) && apply(player, selection.mode(), selection.speedFor(selection.mode()))) {
                    TemporalWatch.playChime(player);
                }
            }
        }
    }

    private void updateSelection(EntityPlayerMP player, WatchSelection selection) {
        selection.save(player);
        sync(player);
    }

    private boolean canControl(EntityPlayerMP player) {
        if (!player.isEntityAlive() || player.hasDisconnected() || !authorized(player)) {
            show(player, "timewalk.control.denied");
            return false;
        }
        if (owner != null && owner != player) {
            show(player, "timewalk.control.busy");
            return false;
        }
        return true;
    }

    /** Returns true when an ability starts or its active multiplier changes. */
    private boolean apply(EntityPlayerMP player, TemporalMode target, int speed) {
        if (target == TemporalMode.NORMAL || (mode == target && activeSpeed == speed)
            || (mode == TemporalMode.PREPARING_REWIND && target == TemporalMode.REWINDING)) {
            resume();
            return false;
        }
        if (target == TemporalMode.REWINDING && !rewind.begin(player)) {
            TimeWalk.LOG.debug("Rewind activation refused ({})", rewind.reason());
            show(player, rewind.reason());
            return false;
        }
        if (mode.rewindSession()) {
            rewind.end();
        }
        owner = player;
        mode = target == TemporalMode.REWINDING ? TemporalMode.PREPARING_REWIND : target;
        activeSpeed = speed;
        worldSteps = target == TemporalMode.ACCELERATED ? 1 : 0;
        activeSince = realTick;
        stopSecondsRemaining = stopSecondsLeft();
        clock.reset();
        projectiles.clear();
        syncAll();
        return true;
    }

    private int stopSecondsLeft() {
        int duration = TimeWalkConfig.stop.durationSeconds;
        if (mode != TemporalMode.STOPPED || duration <= 0) {
            return -1;
        }
        long ticksLeft = 20L * duration - (realTick - activeSince);
        return (int) ((Math.max(0, ticksLeft) + 19) / 20);
    }

    public void resume() {
        if (mode == TemporalMode.NORMAL) {
            return;
        }
        if (mode.rewindSession()) {
            rewind.end();
        }
        mode = TemporalMode.NORMAL;
        activeSpeed = 100;
        stopSecondsRemaining = -1;
        owner = null;
        worldSteps = 1;
        projectiles.clear();
        syncAll();
    }

    public void syncAll() {
        for (EntityPlayerMP player : server.getPlayerList().getPlayers()) {
            sync(player);
        }
    }

    public void sync(EntityPlayerMP player) {
        if (player.connection == null || player.hasDisconnected()) {
            return;
        }
        UUID ownerId = owner == null ? null : owner.getUniqueID();
        boolean immune = owner != null && exempt(owner);
        WatchSelection selection = WatchSelection.read(player);
        TemporalNetwork.CHANNEL.sendTo(new TemporalNetwork.Status(mode, ownerId, immune, activeSpeed,
            selection.mode(), selection.speedFor(selection.mode()), stopSecondsRemaining), player);
    }

    public void playerLeft(EntityPlayerMP player) {
        if (player == owner) {
            resume();
        }
        rewind.resetView();
    }

    public void worldUnloaded(WorldServer world) {
        ArrayDeque<DeferredUpdate> queue = deferred.remove(world);
        if (queue != null) {
            deferredCount -= queue.size();
        }
        rewind.worldUnloaded(world);
    }

    public boolean defer(WorldServer world, DeferredUpdate update) {
        if (worldStep() || applyingDeferred || mode.rewindSession()) {
            return false;
        }
        if (servicingChunks && update instanceof DeferredUpdate.Neighbor) {
            return false;
        }
        if (deferredCount >= QUEUE_LIMIT) {
            drain(world, true);
            if (deferredCount >= QUEUE_LIMIT) {
                if (update instanceof DeferredUpdate.Attack) {
                    EntityPlayerMP previousOwner = owner;
                    resume();
                    drain(world);
                    show(previousOwner, "timewalk.control.damage_limit");
                }
                return false;
            }
        }
        deferred.computeIfAbsent(world, ignored -> new ArrayDeque<>()).addLast(update);
        deferredCount++;
        return true;
    }

    public void drain(WorldServer world) {
        drain(world, false);
    }

    private void drain(WorldServer world, boolean neighborsOnly) {
        ArrayDeque<DeferredUpdate> queue = deferred.remove(world);
        if (queue == null) {
            return;
        }
        deferredCount -= queue.size();
        if (neighborsOnly) {
            var attacks = new ArrayDeque<DeferredUpdate>();
            for (DeferredUpdate update : queue) {
                if (update instanceof DeferredUpdate.Attack) {
                    attacks.addLast(update);
                }
            }
            if (!attacks.isEmpty()) {
                deferred.put(world, attacks);
                deferredCount += attacks.size();
            }
        }
        boolean wasApplying = applyingDeferred;
        applyingDeferred = true;
        try {
            for (DeferredUpdate update : queue) {
                if (!neighborsOnly || update instanceof DeferredUpdate.Neighbor) {
                    update.apply(world);
                }
            }
        } finally {
            applyingDeferred = wasApplying;
        }
    }

    /** Server-thread iteration only. Capture filters this view into its own checkpoint. */
    public Collection<DeferredUpdate> pendingUpdates(WorldServer world) {
        var queue = deferred.get(world);
        return queue == null ? List.of() : Collections.unmodifiableCollection(queue);
    }

    public List<DeferredUpdate> deferred(WorldServer world) {
        ArrayDeque<DeferredUpdate> queue = deferred.get(world);
        return queue == null ? List.of() : List.copyOf(queue);
    }

    public void setDeferred(WorldServer world, List<DeferredUpdate> updates) {
        var old = deferred.remove(world);
        if (old != null) {
            deferredCount -= old.size();
        }
        if (!updates.isEmpty()) {
            deferred.put(world, new ArrayDeque<>(updates));
            deferredCount += updates.size();
        }
    }

    public void onSpawn(Entity entity) {
        if (mode != TemporalMode.STOPPED || !(entity instanceof IProjectile || entity instanceof EntityFireball)
            || TimeWalkConfig.stop.projectiles == TimeWalkConfig.ProjectileMode.FREEZE
            || projectiles.size() >= QUEUE_LIMIT) {
            return;
        }
        Entity shooter = switch (entity) {
            case EntityArrow arrow -> arrow.shootingEntity;
            case EntityThrowable thrown -> thrown.getThrower();
            case EntityFireball fireball -> fireball.shootingEntity;
            default -> null;
        };
        if (shooter == owner) {
            int limit = TimeWalkConfig.stop.projectiles == TimeWalkConfig.ProjectileMode.EXEMPT
                ? Integer.MAX_VALUE : entity.ticksExisted + TimeWalkConfig.stop.projectileTravelTicks;
            projectiles.put(entity, limit);
        }
    }

    public boolean shouldDeferDamage(Entity entity) {
        return mode == TemporalMode.STOPPED && !exempt(entity) && TimeWalkConfig.stop.deferDamage;
    }

    public void finish() {
        resume();
        for (WorldServer world : DimensionManager.getWorlds()) {
            if (world.getMinecraftServer() == server) {
                drain(world);
            }
        }
        rewind.close();
    }

    public static void show(EntityPlayerMP player, String key) {
        if (player != null && player.connection != null && !player.hasDisconnected()) {
            player.sendStatusMessage(new TextComponentTranslation(key), true);
        }
    }
}
