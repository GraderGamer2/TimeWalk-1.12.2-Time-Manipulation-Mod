package timewalk.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SimulationClockTest {
    @Test
    void advancesEveryConfiguredFractionExactly() {
        for (int percent = 0; percent <= 200; percent += 10) {
            SimulationClock clock = new SimulationClock();
            int steps = 0;
            for (int tick = 1; tick <= 200; tick++) {
                steps += clock.advance(percent);
                assertEquals(tick * percent / 100, steps, "Clock at " + percent + "%");
            }
        }
    }

    @Test
    void resetDiscardsThePreviousModePhase() {
        SimulationClock clock = new SimulationClock();
        assertEquals(1, clock.advance(170));
        clock.reset();
        assertEquals(1, clock.advance(170));
        assertEquals(2, clock.advance(170));
    }

    @Test
    void rejectsRatesBeyondTheSupportedRange() {
        SimulationClock clock = new SimulationClock();
        assertThrows(IllegalArgumentException.class, () -> clock.advance(-1));
        assertThrows(IllegalArgumentException.class, () -> clock.advance(201));
    }
}
