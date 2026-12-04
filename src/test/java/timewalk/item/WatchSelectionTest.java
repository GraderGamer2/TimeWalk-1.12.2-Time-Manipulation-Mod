package timewalk.item;

import org.junit.jupiter.api.Test;
import timewalk.config.TimeWalkConfig.FastMultiplier;
import timewalk.config.TimeWalkConfig.SlowMultiplier;
import timewalk.engine.TemporalMode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class WatchSelectionTest {
    @Test
    void cyclesTheFourAbilitiesAndRemembersBothMultipliers() {
        WatchSelection initial = new WatchSelection(TemporalMode.STOPPED, FastMultiplier.X1_7, SlowMultiplier.X0_4);
        WatchSelection fast = initial.nextAbility();
        WatchSelection slow = fast.nextAbility();
        WatchSelection rewind = slow.nextAbility();
        assertEquals(TemporalMode.ACCELERATED, fast.mode());
        assertEquals(170, fast.speedFor(fast.mode()));
        assertEquals(TemporalMode.SLOWED, slow.mode());
        assertEquals(40, slow.speedFor(slow.mode()));
        assertEquals(TemporalMode.REWINDING, rewind.mode());
        assertEquals(initial, rewind.nextAbility());
        assertSame(initial, initial.nextMultiplier());
        assertSame(rewind, rewind.nextMultiplier());
    }

    @Test
    void increasesFastRateAndWrapsAtTwoTimes() {
        WatchSelection selected = new WatchSelection(TemporalMode.ACCELERATED, FastMultiplier.X1_1, SlowMultiplier.X0_3);
        for (int expected = 110; expected <= 200; expected += 10) {
            assertEquals(expected, selected.speedFor(selected.mode()));
            selected = selected.nextMultiplier();
        }
        assertEquals(FastMultiplier.X1_1, selected.fast());
        assertEquals(SlowMultiplier.X0_3, selected.slow());
    }

    @Test
    void decreasesSlowRateAndWrapsAtPointOneTimes() {
        WatchSelection selected = new WatchSelection(TemporalMode.SLOWED, FastMultiplier.X1_5, SlowMultiplier.X0_9);
        for (int expected = 90; expected >= 10; expected -= 10) {
            assertEquals(expected, selected.speedFor(selected.mode()));
            selected = selected.nextMultiplier();
        }
        assertEquals(SlowMultiplier.X0_9, selected.slow());
        assertEquals(FastMultiplier.X1_5, selected.fast());
    }
}
