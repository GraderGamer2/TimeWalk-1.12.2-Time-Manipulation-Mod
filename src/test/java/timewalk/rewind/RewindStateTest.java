package timewalk.rewind;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.NextTickListEntry;
import org.junit.jupiter.api.Test;
import timewalk.rewind.RewindState.ScheduledDelta;
import timewalk.rewind.RewindState.StateTag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RewindStateTest {
    @Test
    void detachesMutableSaveDataAndReusesItOnlyWhileEqual() {
        var live = new NBTTagCompound();
        var nested = new NBTTagCompound();
        nested.setInteger("value", 17);
        live.setTag("ForgeData", nested);
        var first = StateTag.player(live, null);
        var next = StateTag.capture(live, first.mounts(), 1, first);
        assertSame(first.data(), next.data());
        assertNotEquals(first, next);
        assertSame(next, StateTag.capture(live, next.mounts(), 1, next));
        nested.setInteger("value", 29);
        var changed = StateTag.capture(live, next.mounts(), 2, next);
        assertEquals(17, first.data().getCompoundTag("ForgeData").getInteger("value"));
        assertEquals(29, changed.data().getCompoundTag("ForgeData").getInteger("value"));
    }

    @Test
    void rejectsOverdeepDataBeforeCopy() {
        var root = new NBTTagCompound();
        var child = root;
        for (int i = 0; i < 49; i++) {
            var nested = new NBTTagCompound();
            child.setTag("child", nested);
            child = nested;
        }
        assertThrows(RewindState.Boundary.class, () -> StateTag.player(root, null));
    }

    @Test
    void skipsIdenticalPrefixesWithoutDroppingTheLastUpdate() {
        var first = entry(0, 1);
        var second = entry(1, 2);
        var before = List.of(first);
        var after = List.of(first, second);
        assertSame(ScheduledDelta.between(before, before, Set.of()), ScheduledDelta.between(after, after, Set.of()));
        assertIdentical(List.of(second), ScheduledDelta.between(before, after, Set.of()).added());
        assertIdentical(List.of(second), ScheduledDelta.between(after, before, Set.of()).removed());
    }

    @Test
    void samePositionAndBlockStillPreserveReschedules() {
        var previous = entry(1, 3);
        var later = entry(1, 7);
        var delta = ScheduledDelta.between(List.of(previous), List.of(later), Set.of());
        assertSame(previous, delta.removed().getFirst());
        assertSame(later, delta.added().getFirst());
    }

    @Test
    void sortedMergeMatchesIdentityDifferenceIncludingChunkInitialization() {
        Random random = new Random(86420312L);
        for (int sample = 0; sample < 150; sample++) {
            var before = new ArrayList<NextTickListEntry>();
            var after = new ArrayList<NextTickListEntry>();
            Set<NextTickListEntry> initial = Collections.newSetFromMap(new IdentityHashMap<>());
            for (int i = 0; i < 128; i++) {
                var a = entry(i, random.nextInt(32));
                if (random.nextBoolean()) before.add(a);
                if (random.nextBoolean()) {
                    var b = random.nextBoolean() ? a : entry(i, random.nextInt(32));
                    after.add(b);
                    if (random.nextInt(5) == 0) initial.add(b);
                }
            }
            Collections.sort(before);
            Collections.sort(after);
            var delta = ScheduledDelta.between(before, after, initial);
            assertIdentical(before.stream().filter(a -> after.stream().noneMatch(b -> a == b)).toList(), delta.removed());
            assertIdentical(after.stream().filter(b -> !initial.contains(b) && before.stream().noneMatch(a -> a == b))
                .toList(), delta.added());
        }
    }

    private static NextTickListEntry entry(int x, long time) {
        var tick = new NextTickListEntry(new BlockPos(x, 4, 0), null);
        tick.scheduledTime = time;
        return tick;
    }

    private static void assertIdentical(List<?> expected, List<?> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i), actual.get(i));
        }
    }
}
