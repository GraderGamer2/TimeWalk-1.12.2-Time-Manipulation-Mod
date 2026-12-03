package timewalk.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SimulationClockTest {
    @Test
    void advancesEveryConfiguredFractionExactly() {
        for (int percent : new int[]{0, 5, 10, 25, 50, 75, 100}) {
            SimulationClock clock = new SimulationClock();
            int steps = 0;
            for (int tick = 0; tick < 200; tick++) {
                if (clock.advance(percent)) {
                    steps++;
                }
            }
            assertEquals(percent * 2, steps);
        }
    }

    @Test
    void resetDiscardsThePreviousModePhase() {
        SimulationClock clock = new SimulationClock();
        assertFalse(clock.advance(75));
        clock.reset();
        assertFalse(clock.advance(75));
        assertTrue(clock.advance(75));
    }
}
