package timewalk.rewind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/** A checkpoint may gain or lose chunks after a frame already owns its queue. */
final class SnapshotQueue<T> {
    private ArrayList<T> entries;
    private List<T> shared;

    SnapshotQueue(int capacity) {
        entries = new ArrayList<>(capacity);
    }

    int size() {
        return entries.size();
    }

    void add(T entry) {
        if (shared != null) {
            detach();
        }
        entries.add(entry);
    }

    void removeIf(Predicate<T> predicate) {
        if (!entries.isEmpty()) {
            if (shared != null) {
                detach();
            }
            entries.removeIf(predicate);
        }
    }

    List<T> freeze() {
        if (shared == null) {
            shared = entries.isEmpty() ? List.of() : Collections.unmodifiableList(entries);
        }
        return shared;
    }

    private void detach() {
        entries = new ArrayList<>(entries);
        shared = null;
    }
}
