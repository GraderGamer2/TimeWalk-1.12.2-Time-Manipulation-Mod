package timewalk.engine;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Complete, monotonically ordered tick records with oldest-first eviction. */
public final class History<T> {
    public static final int MAX_FRAMES = 200;
    public static final long MAX_NANOS = Duration.ofSeconds(10).toNanos();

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
            removeOldest();
        }
        entries.addLast(new Entry<>(frame, time, weight));
        bytes += weight;
        return true;
    }

    public void expire(long now) {
        while (!entries.isEmpty() && now - entries.getFirst().time() >= MAX_NANOS) {
            removeOldest();
        }
    }

    public boolean anyMatch(Predicate<? super T> predicate) {
        return countNewerThanMatch(predicate) >= 0;
    }

    /** Keep only the uninterrupted suffix newer than the last unavailable frame. */
    public boolean discardThroughNewestMatch(Predicate<? super T> predicate) {
        int remaining = countNewerThanMatch(predicate);
        if (remaining < 0) {
            return false;
        }
        keepNewest(remaining);
        return true;
    }

    public List<T> newestFirst() {
        List<T> frames = new ArrayList<>(entries.size());
        entries.descendingIterator().forEachRemaining(entry -> frames.add(entry.frame()));
        return frames;
    }

    public void keepNewest(int count) {
        while (entries.size() > count) {
            removeOldest();
        }
    }

    private int countNewerThanMatch(Predicate<? super T> predicate) {
        int newer = 0;
        for (var iterator = entries.descendingIterator(); iterator.hasNext(); newer++) {
            if (predicate.test(iterator.next().frame())) {
                return newer;
            }
        }
        return -1;
    }

    private void removeOldest() {
        bytes -= entries.removeFirst().weight();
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
