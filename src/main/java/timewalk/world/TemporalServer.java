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
import timewalk.config.TimeWalkConfig;
import timewalk.engine.PlayerClock;
import timewalk.engine.SimulationClock;
import timewalk.engine.TemporalAction;
import timewalk.engine.TemporalMode;
import timewalk.net.TemporalNetwork;
import timewalk.rewind.RewindEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TemporalServer {
    private static final int QUEUE_LIMIT = 16_384;
    private static final int REWIND_LEASE_TICKS = 35;

    private final MinecraftServer server;
    private final SimulationClock clock = new SimulationClock();
    private final RewindEngine rewind;
    private final Map<WorldServer, ArrayDeque<DeferredUpdate>> deferred = new IdentityHashMap<>();
    private final Map<Entity, Integer> projectiles = new IdentityHashMap<>();

    private TemporalMode mode = TemporalMode.NORMAL;
    private EntityPlayerMP owner;
    private int worldSteps = 1;
    private boolean extraWorldStep;
    private long realTick;
    private long activeSince;
    private long rewindLease;
    private int deferredCount;
    private boolean applyingDeferred;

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
            case NORMAL, ACCELERATED -> false;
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
        return mode == TemporalMode.REWINDING || (mode == TemporalMode.STOPPED && player != owner);
    }

    public void onTickStart() {
        realTick++;
        if (owner != null && (!owner.isEntityAlive() || owner.hasDisconnected()
            || server.getPlayerList().getPlayerByUUID(owner.getUniqueID()) != owner)) {
            resume();
        }
        if (mode == TemporalMode.STOPPED && TimeWalkConfig.stop.durationSeconds > 0
            && realTick - activeSince >= 20L * TimeWalkConfig.stop.durationSeconds) {
            resume();
        }
        if (mode == TemporalMode.REWINDING && (realTick > rewindLease || !rewind.available())) {
            resume();
        }

        worldSteps = switch (mode) {
            case NORMAL -> 1;
            case SLOWED, ACCELERATED -> clock.advance(worldPercent());
            case STOPPED, REWINDING -> 0;
        };

        if (mode == TemporalMode.REWINDING && !rewind.step(owner, TimeWalkConfig.rewind.temporalImmunity)) {
            EntityPlayerMP previousOwner = owner;
            String reason = rewind.reason();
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
        if (mode != TemporalMode.REWINDING) {
            rewind.record();
        }
    }

    public boolean authorized(EntityPlayerMP player) {
        return server.isDedicatedServer()
            ? TimeWalkConfig.server.allowOperators && player.canUseCommand(2, "timewalk")
            : player.getName().equals(server.getServerOwner());
    }

    public void request(EntityPlayerMP player, TemporalAction action) {
        if (action == TemporalAction.RELEASE_REWIND) {
            if (mode == TemporalMode.REWINDING && owner == player) {
                resume();
            }
            return;
        }
        if (!player.isEntityAlive() || player.hasDisconnected() || !authorized(player)) {
            show(player, "timewalk.control.denied");
            return;
        }
        if (owner != null && owner != player) {
            show(player, "timewalk.control.busy");
            return;
        }

        switch (action) {
            case TOGGLE_STOP -> toggle(player, TemporalMode.STOPPED);
            case TOGGLE_SLOW -> toggle(player, TemporalMode.SLOWED);
            case TOGGLE_FAST -> toggle(player, TemporalMode.ACCELERATED);
            case HOLD_REWIND -> {
                if (mode != TemporalMode.REWINDING) {
                    if (!rewind.begin(player)) {
                        show(player, rewind.reason());
                        return;
                    }
                    select(player, TemporalMode.REWINDING);
                }
                rewindLease = realTick + REWIND_LEASE_TICKS;
            }
            case RESUME -> resume();
            default -> throw new IllegalStateException(action.name());
        }
    }

    private void toggle(EntityPlayerMP player, TemporalMode target) {
        if (mode == target) {
            resume();
        } else {
            select(player, target);
        }
    }

    private void select(EntityPlayerMP player, TemporalMode target) {
        if (mode == TemporalMode.REWINDING) {
            rewind.end();
        }
        owner = player;
        mode = target;
        worldSteps = target == TemporalMode.ACCELERATED ? 1 : 0;
        activeSince = realTick;
        clock.reset();
        projectiles.clear();
        syncAll();
        switch (target) {
            case SLOWED -> show(player, "timewalk.mode.slowed", TimeWalkConfig.slow.multiplier.toString());
            case ACCELERATED -> show(player, "timewalk.mode.accelerated", TimeWalkConfig.fast.multiplier.toString());
            case STOPPED -> show(player, "timewalk.mode.stopped");
            case REWINDING -> show(player, "timewalk.mode.rewinding");
            default -> throw new IllegalArgumentException(target.name());
        }
    }

    public void resume() {
        if (mode == TemporalMode.NORMAL) {
            return;
        }
        if (mode == TemporalMode.REWINDING) {
            rewind.end();
        }
        EntityPlayerMP previousOwner = owner;
        mode = TemporalMode.NORMAL;
        owner = null;
        worldSteps = 1;
        projectiles.clear();
        syncAll();
        show(previousOwner, "timewalk.mode.normal");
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
        TemporalNetwork.CHANNEL.sendTo(new TemporalNetwork.Status(mode, ownerId, immune, worldPercent()), player);
    }

    private int worldPercent() {
        return switch (mode) {
            case SLOWED -> TimeWalkConfig.slow.multiplier.percent();
            case ACCELERATED -> TimeWalkConfig.fast.multiplier.percent();
            default -> 100;
        };
    }

    public void playerLeft(EntityPlayerMP player) {
        if (player == owner) {
            resume();
        }
        rewind.boundary("timewalk.history.topology");
    }

    public void worldUnloaded(WorldServer world) {
        ArrayDeque<DeferredUpdate> queue = deferred.remove(world);
        if (queue != null) {
            deferredCount -= queue.size();
        }
        rewind.boundary("timewalk.history.topology");
    }

    public boolean defer(WorldServer world, DeferredUpdate update) {
        if (worldStep() || applyingDeferred || mode == TemporalMode.REWINDING) {
            return false;
        }
        if (deferredCount == QUEUE_LIMIT) {
            EntityPlayerMP previousOwner = owner;
            resume();
            drain(world);
            show(previousOwner, "timewalk.control.queue_limit");
            return false;
        }
        deferred.computeIfAbsent(world, ignored -> new ArrayDeque<>()).addLast(update);
        deferredCount++;
        return true;
    }

    public void drain(WorldServer world) {
        ArrayDeque<DeferredUpdate> queue = deferred.remove(world);
        if (queue == null) {
            return;
        }
        deferredCount -= queue.size();
        applyingDeferred = true;
        try {
            DeferredUpdate update;
            while ((update = queue.pollFirst()) != null) {
                update.apply(world);
            }
        } finally {
            applyingDeferred = false;
        }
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

    public static void show(EntityPlayerMP player, String key, Object... arguments) {
        if (player != null && player.connection != null && !player.hasDisconnected()) {
            player.sendStatusMessage(new TextComponentTranslation(key, arguments), true);
        }
    }
}
