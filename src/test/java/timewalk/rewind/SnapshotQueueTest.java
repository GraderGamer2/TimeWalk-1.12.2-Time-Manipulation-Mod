package timewalk.rewind;

import org.junit.jupiter.api.Test;
import timewalk.rewind.RewindFrame.QueueChange;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotQueueTest {
    @Test
    void chunkChangesCannotModifyEarlierFrames() {
        SnapshotQueue<Integer> queue = queue(1, 2, 3);
        var old = queue.freeze();
        assertSame(old, queue.freeze());
        assertThrows(UnsupportedOperationException.class, () -> old.add(4));
        queue.add(4);
        var expanded = queue.freeze();
        queue.removeIf(entry -> entry == 2);
        assertEquals(List.of(1, 2, 3), old);
        assertEquals(List.of(1, 2, 3, 4), expanded);
        assertEquals(List.of(1, 3, 4), queue.freeze());
    }

    @Test
    void changesAtTheSamePositionKeepOrderAndMultiplicity() {
        // The tens digit represents the position. Positions 4 and 5 are outside the recording.
        var older = queue(10, 11, 10, 20);
        var newer = queue(10, 11, 10, 30, 31);
        var delta = QueueChange.between(older, newer, value -> value / 10);
        older.removeIf(x -> true);
        newer.add(20);
        var current = List.of(40, 10, 11, 10, 30, 31, 50);
        assertTrue(delta.matchesAfter(current));
        assertFalse(delta.matchesAfter(List.of(10, 10, 11, 30, 31)));
        assertFalse(delta.matchesAfter(List.of(10, 11, 10, 30)));
        assertFalse(delta.matchesAfter(List.of(10, 11, 10, 30, 31, 31)));
        var previous = delta.replace(current, true);
        assertEquals(List.of(40, 10, 11, 10, 20, 50), previous);
        assertEquals(current, delta.replace(previous, false));
    }

    private static SnapshotQueue<Integer> queue(int... initial) {
        var result = new SnapshotQueue<Integer>(initial.length);
        for (int entry : initial) {
            result.add(entry);
        }
        return result;
    }
}
