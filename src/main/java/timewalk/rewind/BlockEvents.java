package timewalk.rewind;

import net.minecraft.block.BlockEventData;
import net.minecraft.world.WorldServer;
import timewalk.mixin.WorldServerAccess;

import java.lang.reflect.Field;
import java.util.List;

/** WorldServer's queue element type is package-private. Resolve its field once on first use. */
final class BlockEvents {
    private static Field queueField;

    private BlockEvents() {}

    static List<BlockEventData> copy(WorldServer world) {
        return List.copyOf(activeQueue(world));
    }

    static void replace(WorldServer world, List<BlockEventData> events) {
        List<BlockEventData> active = activeQueue(world);
        active.clear();
        active.addAll(events);
    }

    @SuppressWarnings("unchecked")
    private static List<BlockEventData> activeQueue(WorldServer world) {
        try {
            if (queueField == null) {
                try {
                    queueField = WorldServer.class.getDeclaredField("blockEventQueue");
                } catch (NoSuchFieldException developmentNameMissing) {
                    queueField = WorldServer.class.getDeclaredField("field_147490_S");
                }
                queueField.setAccessible(true);
            }
            List<BlockEventData>[] queues = (List<BlockEventData>[]) queueField.get(world);
            int active = ((WorldServerAccess) world).timewalk$getBlockEventIndex();
            if (!queues[active ^ 1].isEmpty()) {
                throw new RewindState.Boundary("timewalk.history.unsupported");
            }
            return queues[active];
        } catch (ReflectiveOperationException problem) {
            throw new IllegalStateException("Could not read the world block event queue", problem);
        }
    }
}
