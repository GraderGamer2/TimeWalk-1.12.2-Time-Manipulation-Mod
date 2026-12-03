package timewalk.config;

import net.minecraftforge.common.config.Config;

@Config(modid = "timewalk")
public final class TimeWalkConfig {
    @Config.Name("Time Stop")
    public static final Stop stop = new Stop();
    @Config.Name("Time Slow")
    public static final Slow slow = new Slow();
    @Config.Name("Time Rewind")
    public static final Rewind rewind = new Rewind();
    @Config.Name("Dedicated Server")
    public static final Server server = new Server();

    private TimeWalkConfig() {}

    public static final class Stop {
        @Config.RangeInt(min = 0, max = 1200)
        @Config.Comment("Maximum seconds before resuming. Zero allows unlimited Time Stop.")
        public int durationSeconds = 0;
        @Config.Comment("How projectiles launched by the activator behave during Time Stop.")
        public ProjectileMode projectiles = ProjectileMode.FREEZE;
        @Config.RangeInt(min = 1, max = 40)
        public int projectileTravelTicks = 3;
        @Config.Comment("Queue attacks on frozen living entities until world simulation resumes.")
        public boolean deferDamage = false;
    }

    public static final class Slow {
        @Config.RangeInt(min = 5, max = 100)
        public int worldSpeedPercent = 25;
        public boolean temporalImmunity = true;
    }

    public static final class Rewind {
        public boolean temporalImmunity = true;
        @Config.RangeInt(min = 16, max = 512)
        public int historyMiB = 256;
        @Config.RangeInt(min = 25, max = 100)
        public int playbackSpeedPercent = 100;
    }

    public static final class Server {
        @Config.Comment("Allow level-2 operators to use Time Stop and Time Slow on a dedicated server.")
        public boolean allowOperators = false;
    }

    public enum ProjectileMode {
        FREEZE,
        TRAVEL_BRIEFLY,
        EXEMPT
    }
}
