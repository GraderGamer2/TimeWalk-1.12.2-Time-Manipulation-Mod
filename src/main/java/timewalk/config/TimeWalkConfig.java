package timewalk.config;

import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.Configuration;

import java.io.File;

@Config(modid = "timewalk")
public final class TimeWalkConfig {
    private static final String SLOW_CATEGORY = "general.time slow";
    private static final String REWIND_CATEGORY = "general.time rewind";

    @Config.Name("Time Stop")
    public static final Stop stop = new Stop();
    @Config.Name("Time Slow")
    public static final Slow slow = new Slow();
    @Config.Name("Time Speed Up")
    public static final Fast fast = new Fast();
    @Config.Name("Time Rewind")
    public static final Rewind rewind = new Rewind();
    @Config.Name("Dedicated Server")
    public static final Server server = new Server();

    private TimeWalkConfig() {}

    public static void migrateLegacy(File file) {
        if (!file.isFile()) {
            return;
        }
        Configuration config = new Configuration(file);
        if (config.hasKey(SLOW_CATEGORY, "worldSpeedPercent")) {
            var category = config.getCategory(SLOW_CATEGORY);
            int oldPercent = category.remove("worldSpeedPercent").getInt(25);
            if (!category.containsKey("multiplier")) {
                config.get(SLOW_CATEGORY, "multiplier", SlowMultiplier.fromLegacyPercent(oldPercent).name());
            }
        }
        if (config.hasKey(REWIND_CATEGORY, "playbackSpeedPercent")) {
            config.getCategory(REWIND_CATEGORY).remove("playbackSpeedPercent");
        }
        if (config.hasChanged()) {
            config.save();
        }
    }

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
        @Config.LangKey("timewalk.config.multiplier")
        @Config.Comment("World simulation multiplier while Time Slow is active.")
        public SlowMultiplier multiplier = SlowMultiplier.X0_3;
        public boolean temporalImmunity = true;
    }

    public static final class Fast {
        @Config.LangKey("timewalk.config.multiplier")
        @Config.Comment("World simulation multiplier while Time Speed Up is active.")
        public FastMultiplier multiplier = FastMultiplier.X1_5;
    }

    public static final class Rewind {
        public boolean temporalImmunity = true;
        @Config.RangeInt(min = 16, max = 512)
        public int historyMiB = 256;
    }

    public static final class Server {
        @Config.Comment("Allow level-2 operators to stop, slow or speed up time on a dedicated server.")
        public boolean allowOperators = false;
    }

    public enum ProjectileMode {
        FREEZE,
        TRAVEL_BRIEFLY,
        EXEMPT
    }

    public enum SlowMultiplier {
        X0_9(90), X0_8(80), X0_7(70), X0_6(60), X0_5(50),
        X0_4(40), X0_3(30), X0_2(20), X0_1(10);

        private final int percent;

        SlowMultiplier(int percent) {
            this.percent = percent;
        }

        public int percent() {
            return percent;
        }

        static SlowMultiplier fromLegacyPercent(int percent) {
            int clamped = Math.max(10, Math.min(90, percent));
            return values()[9 - (clamped + 5) / 10];
        }

        @Override
        public String toString() {
            return formatMultiplier(percent);
        }
    }

    public enum FastMultiplier {
        X1_1(110), X1_2(120), X1_3(130), X1_4(140), X1_5(150),
        X1_6(160), X1_7(170), X1_8(180), X1_9(190), X2_0(200);

        private final int percent;

        FastMultiplier(int percent) {
            this.percent = percent;
        }

        public int percent() {
            return percent;
        }

        @Override
        public String toString() {
            return formatMultiplier(percent);
        }
    }

    private static String formatMultiplier(int percent) {
        return (percent / 100) + "." + (percent % 100 / 10) + "×";
    }
}
