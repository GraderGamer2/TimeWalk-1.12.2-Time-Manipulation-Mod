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

    public int advance(int percent) {
        if (percent < 0 || percent > 200) {
            throw new IllegalArgumentException("Speed must be in [0, 200]");
        }
        int accumulated = remainder + percent;
        remainder = accumulated % 100;
        return accumulated / 100;
    }
}
