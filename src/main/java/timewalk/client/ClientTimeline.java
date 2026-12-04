package timewalk.client;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.MathHelper;
import timewalk.engine.PlayerClock;
import timewalk.engine.SimulationClock;
import timewalk.engine.TemporalMode;
import timewalk.net.TemporalNetwork;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;

/** Client-side temporal phase. This class can be loaded without Minecraft client classes. */
public final class ClientTimeline {
    private static final SimulationClock CLOCK = new SimulationClock();
    private static final long TICK_NANOS = 50_000_000L;
    private static final Map<Entity, Long> POSE_TIMES = new WeakHashMap<>();
    private static TemporalMode mode = TemporalMode.NORMAL;
    private static UUID owner;
    private static boolean immune;
    private static int speed = 100;
    private static int worldSteps = 1;
    private static boolean extraWorldStep;
    private static int elapsed;
    private static int interval = 1;

    private ClientTimeline() {}

    public static void accept(TemporalNetwork.Status status) {
        if (mode == status.mode && Objects.equals(owner, status.owner) && speed == status.speed && immune == status.immune) {
            return;
        }
        mode = status.mode;
        owner = status.owner;
        immune = status.immune;
        speed = status.speed;
        worldSteps = mode == TemporalMode.NORMAL || mode == TemporalMode.ACCELERATED ? 1 : 0;
        CLOCK.reset();
        POSE_TIMES.clear();
        elapsed = 0;
        interval = ticksAtCurrentRate();
    }

    public static void tick() {
        worldSteps = switch (mode) {
            case NORMAL -> 1;
            case SLOWED, ACCELERATED -> CLOCK.advance(speed);
            case STOPPED, PREPARING_REWIND, REWINDING -> 0;
        };
        if (mode != TemporalMode.SLOWED) {
            return;
        }
        if (worldStep()) {
            elapsed = 0;
            interval = ticksAtCurrentRate();
        } else {
            elapsed = Math.min(interval, elapsed + 1);
        }
    }

    private static int ticksAtCurrentRate() {
        return (100 - CLOCK.remainder() + speed - 1) / speed;
    }

    public static boolean worldStep() {
        return worldSteps > 0;
    }

    public static boolean needsExtraWorldStep() {
        return worldSteps > 1;
    }

    public static boolean isExtraWorldStep() {
        return extraWorldStep;
    }

    public static void runExtraWorldStep(Runnable simulation) {
        extraWorldStep = true;
        try {
            simulation.run();
        } finally {
            extraWorldStep = false;
        }
    }

    public static boolean canSimulate(Entity entity) {
        if (extraWorldStep && PlayerClock.includes(entity)) {
            return false;
        }
        return worldStep() || exempt(entity);
    }

    public static boolean exempt(Entity entity) {
        if (immune) {
            if (entity instanceof EntityPlayer && entity.getUniqueID().equals(owner)) {
                return true;
            }
            if (entity.isBeingRidden() && mode != TemporalMode.REWINDING) {
                for (Entity passenger : entity.getRecursivePassengers()) {
                    if (passenger instanceof EntityPlayer && passenger.getUniqueID().equals(owner)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean blocksInteraction(EntityPlayer entity) {
        return mode.rewindSession() || (mode == TemporalMode.STOPPED && !exempt(entity));
    }

    public static boolean rewinding() {
        return mode == TemporalMode.REWINDING;
    }

    public static boolean freezesFireAnimation() {
        return mode == TemporalMode.STOPPED || mode == TemporalMode.PREPARING_REWIND;
    }

    public static boolean receivesMotion() {
        return mode == TemporalMode.REWINDING || mode == TemporalMode.STOPPED;
    }

    public static void notePose(Entity entity) {
        entity.prevRotationYaw = entity.rotationYaw - MathHelper.wrapDegrees(entity.rotationYaw - entity.prevRotationYaw);
        POSE_TIMES.put(entity, System.nanoTime());
    }

    public static boolean hasRewindPose(Entity entity) {
        return rewinding() && POSE_TIMES.containsKey(entity);
    }

    public static float entityPartialTick(Entity entity, float partial) {
        if (exempt(entity)) {
            return partial;
        }
        if (!receivesMotion()) {
            return partialTick(partial);
        }
        Long time = POSE_TIMES.get(entity);
        if (time == null) {
            return 1.0F;
        }
        return Math.min(1.0F, (System.nanoTime() - time) / (float) TICK_NANOS);
    }

    public static float partialTick(float partial) {
        return switch (mode) {
            case STOPPED, PREPARING_REWIND -> 1.0F;
            case SLOWED -> Math.min(1.0F, (elapsed + partial) / interval);
            case REWINDING, NORMAL, ACCELERATED -> partial;
        };
    }
}
