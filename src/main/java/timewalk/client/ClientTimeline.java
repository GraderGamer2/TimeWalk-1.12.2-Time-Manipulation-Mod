package timewalk.client;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import timewalk.engine.SimulationClock;
import timewalk.engine.TemporalMode;
import timewalk.net.TemporalNetwork;

import java.util.UUID;
import java.util.Map;
import java.util.WeakHashMap;

/** Client-side temporal phase. This class can be loaded without Minecraft client classes. */
public final class ClientTimeline {
    private static final SimulationClock CLOCK = new SimulationClock();
    private static final Map<Entity, Long> POSE_TIMES = new WeakHashMap<>();
    private static TemporalMode mode = TemporalMode.NORMAL;
    private static UUID owner;
    private static boolean immune;
    private static int speed = 100;
    private static int playbackSpeed = 100;
    private static boolean worldStep = true;
    private static int elapsed;
    private static int interval = 1;

    private ClientTimeline() {}

    public static void accept(TemporalNetwork.Status status) {
        mode = status.mode;
        owner = status.owner;
        immune = status.immune;
        speed = status.speed;
        playbackSpeed = status.playbackSpeed;
        worldStep = mode == TemporalMode.NORMAL;
        CLOCK.reset();
        POSE_TIMES.clear();
        elapsed = 0;
        interval = ticksAtCurrentRate();
    }

    public static void clear() {
        accept(new TemporalNetwork.Status());
    }

    public static void tick() {
        worldStep = switch (mode) {
            case NORMAL -> true;
            case SLOWED -> CLOCK.advance(speed);
            case STOPPED, REWINDING -> false;
        };
        if (worldStep) {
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
        return worldStep;
    }

    public static boolean canSimulate(Entity entity) {
        return worldStep || exempt(entity);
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
        return mode == TemporalMode.REWINDING || (mode == TemporalMode.STOPPED && !exempt(entity));
    }

    public static boolean rewinding() {
        return mode == TemporalMode.REWINDING;
    }

    public static boolean receivesMotion() {
        return mode == TemporalMode.REWINDING || mode == TemporalMode.STOPPED;
    }

    public static void notePose(Entity entity) {
        POSE_TIMES.put(entity, System.nanoTime());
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
        long duration = mode == TemporalMode.REWINDING ? 5_000_000_000L / playbackSpeed : 50_000_000L;
        return Math.min(1.0F, (System.nanoTime() - time) / (float) duration);
    }

    public static float partialTick(float partial) {
        return switch (mode) {
            case STOPPED -> 1.0F;
            case SLOWED -> Math.min(1.0F, (elapsed + partial) / interval);
            case REWINDING, NORMAL -> partial;
        };
    }
}
