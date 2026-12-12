package timewalk.rewind;

import com.sun.management.ThreadMXBean;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.NextTickListEntry;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Optional microbenchmark of the real scheduled-tick differ, independent of rendering. */
public final class QueueBenchmark {
    private static volatile Object result;

    public static void main(String[] args) {
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int size : new int[] {256, 4096, 16384}) {
            run(bean, size, false);
            run(bean, size, true);
        }
    }

    private static void run(ThreadMXBean bean, int size, boolean changes) {
        var before = new ArrayList<NextTickListEntry>(size);
        var after = new ArrayList<NextTickListEntry>(size);
        Set<NextTickListEntry> initial = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < size; i++) {
            var tick = entry(i, i);
            before.add(tick);
            after.add(changes && i % 32 == 0 ? entry(i, i + size) : tick);
        }
        Collections.sort(after);
        int samples = 1024;
        long id = Thread.currentThread().threadId();
        long[] nanos = new long[samples];
        long[] bytes = new long[samples];
        for (int i = -512; i < samples; i++) {
            long startBytes = bean.getThreadAllocatedBytes(id);
            long start = bean.getCurrentThreadCpuTime();
            var delta = RewindState.ScheduledDelta.between(before, after, initial);
            result = delta;
            long time = bean.getCurrentThreadCpuTime() - start;
            long allocated = bean.getThreadAllocatedBytes(id) - startBytes;
            int expected = changes ? size / 32 : 0;
            if (delta.added().size() != expected || delta.removed().size() != expected) {
                throw new AssertionError("Wrong delta");
            }
            if (i >= 0) {
                nanos[i] = time;
                bytes[i] = allocated;
            }
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        System.out.printf("size=%d changed=%s median_cpu_ns=%d p95_cpu_ns=%d median_allocated_bytes=%d%n",
            size, changes, nanos[samples / 2], nanos[samples * 95 / 100], bytes[samples / 2]);
    }

    private static NextTickListEntry entry(int x, int time) {
        var tick = new NextTickListEntry(new BlockPos(x, 4, 0), null);
        tick.scheduledTime = time;
        return tick;
    }
}
