package timewalk.item;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagCompound;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.config.TimeWalkConfig.FastMultiplier;
import timewalk.config.TimeWalkConfig.SlowMultiplier;
import timewalk.engine.TemporalMode;

/** A player's controls live outside the inventory state restored by rewind. */
public record WatchSelection(TemporalMode mode, FastMultiplier fast, SlowMultiplier slow) {
    private static final String ABILITY = "Ability";
    private static final String FAST = "Fast";
    private static final String SLOW = "Slow";

    public static WatchSelection read(EntityPlayer player) {
        NBTTagCompound data = player.getEntityData().getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG)
            .getCompoundTag(TimeWalk.ID);
        TemporalMode chosen = readEnum(data, ABILITY, TemporalMode.STOPPED);
        return new WatchSelection(chosen == TemporalMode.NORMAL || chosen == TemporalMode.PREPARING_REWIND
            ? TemporalMode.STOPPED : chosen,
            readEnum(data, FAST, TimeWalkConfig.fast.multiplier), readEnum(data, SLOW, TimeWalkConfig.slow.multiplier));
    }

    public void save(EntityPlayer player) {
        NBTTagCompound root = player.getEntityData();
        NBTTagCompound persisted = root.getCompoundTag(EntityPlayer.PERSISTED_NBT_TAG);
        NBTTagCompound data = persisted.getCompoundTag(TimeWalk.ID);
        data.setString(ABILITY, mode.name());
        data.setString(FAST, fast.name());
        data.setString(SLOW, slow.name());
        persisted.setTag(TimeWalk.ID, data);
        root.setTag(EntityPlayer.PERSISTED_NBT_TAG, persisted);
    }

    public WatchSelection nextAbility() {
        TemporalMode next = switch (mode) {
            case NORMAL, PREPARING_REWIND, REWINDING -> TemporalMode.STOPPED;
            case STOPPED -> TemporalMode.ACCELERATED;
            case ACCELERATED -> TemporalMode.SLOWED;
            case SLOWED -> TemporalMode.REWINDING;
        };
        return new WatchSelection(next, fast, slow);
    }

    public WatchSelection nextMultiplier() {
        return switch (mode) {
            case ACCELERATED -> new WatchSelection(mode, next(fast, FastMultiplier.values()), slow);
            case SLOWED -> new WatchSelection(mode, fast, next(slow, SlowMultiplier.values()));
            default -> this;
        };
    }

    public int speedFor(TemporalMode ability) {
        return switch (ability) {
            case ACCELERATED -> fast.percent();
            case SLOWED -> slow.percent();
            default -> 100;
        };
    }

    private static <E extends Enum<E>> E next(E current, E[] options) {
        return options[(current.ordinal() + 1) % options.length];
    }

    private static <E extends Enum<E>> E readEnum(NBTTagCompound data, String key, E fallback) {
        if (!data.hasKey(key)) {
            return fallback;
        }
        try {
            return Enum.valueOf(fallback.getDeclaringClass(), data.getString(key));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
