package timewalk.engine;

/** An exact percent accumulator. Networking and rendering keep their own cadence. */
public final class SimulationClock {
    private int remainder;

    public void reset() {
        remainder = 0;
    }

    public int remainder() {
        return remainder;
    }

    public boolean advance(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("Speed must be in [0, 100]");
        }
        remainder += percent;
        if (remainder < 100) {
            return false;
        }
        remainder -= 100;
        return true;
    }
}
