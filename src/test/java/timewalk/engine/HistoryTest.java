package timewalk.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class HistoryTest {
    @Test
    void evictsWholeFramesAtTheTickLimit() {
        History<Integer> history = new History<>();
        for (int i = 0; i <= 200; i++) {
            assertTrue(history.add(i, i, 1, 512));
        }
        assertEquals(200, history.size());
        for (int i = 200; i > 0; i--) {
            assertEquals(i, history.newest());
            history.removeNewest();
        }
        assertNull(history.newest());
    }

    @Test
    void limitsWallTimeEvenWhenServerTicksAreDelayed() {
        History<String> history = new History<>();
        history.add("old", 0, 2, 32);
        history.add("new", Duration.ofSeconds(4).toNanos(), 2, 32);
        history.expire(Duration.ofSeconds(10).toNanos());
        assertEquals(1, history.size());
        assertEquals("new", history.newest());
    }

    @Test
    void dropsIncompleteTimelineWhenAFrameCannotFit() {
        History<Integer> history = new History<>();
        history.add(1, 0, 50, 100);
        history.add(2, 1, 50, 100);
        assertTrue(history.add(3, 2, 60, 100));
        assertEquals(1, history.size());
        assertFalse(history.add(4, 3, 101, 100));
        assertNull(history.newest());
    }
}
