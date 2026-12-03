package timewalk.engine;

import java.time.Duration;
import java.util.ArrayDeque;

/** Complete, monotonically ordered tick records with oldest-first eviction. */
public final class History<T> {
    public static final int MAX_FRAMES = 200;
    static final long MAX_NANOS = Duration.ofSeconds(10).toNanos();

    private final ArrayDeque<Entry<T>> entries = new ArrayDeque<>(MAX_FRAMES);
    private long bytes;

    public boolean add(T frame, long time, long weight, long budget) {
        if (weight <= 0 || budget < 0) {
            throw new IllegalArgumentException("Invalid history weight or budget");
        }
        if (weight > budget) {
            clear();
            return false;
        }
        expire(time);
        while (entries.size() >= MAX_FRAMES || bytes > budget - weight) {
            bytes -= entries.removeFirst().weight();
        }
        entries.addLast(new Entry<>(frame, time, weight));
        bytes += weight;
        return true;
    }

    public void expire(long now) {
        while (!entries.isEmpty() && now - entries.getFirst().time() >= MAX_NANOS) {
            bytes -= entries.removeFirst().weight();
        }
    }

    public T newest() {
        Entry<T> entry = entries.peekLast();
        return entry == null ? null : entry.frame();
    }

    public void removeNewest() {
        bytes -= entries.removeLast().weight();
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
        bytes = 0;
    }

    private record Entry<T>(T frame, long time, long weight) {}
}
