package timewalk.mixin;

import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;
import java.util.TreeSet;

@Mixin(WorldServer.class)
public interface WorldServerAccess {
    @Accessor Set<NextTickListEntry> getPendingTickListEntriesHashSet();
    @Accessor TreeSet<NextTickListEntry> getPendingTickListEntriesTreeSet();
    @Accessor("blockEventCacheIndex") int timewalk$getBlockEventIndex();

}
