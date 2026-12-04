package timewalk.mixin;

import net.minecraft.server.management.PlayerChunkMapEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import timewalk.TimeWalk;

@Mixin(PlayerChunkMapEntry.class)
abstract class PlayerChunkMapEntryMixin {
    @Inject(method = "sendToPlayers", at = @At("RETURN"))
    private void timewalk$observeSentChunk(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue()) {
            return;
        }
        var entry = (PlayerChunkMapEntry) (Object) this;
        var chunk = entry.getChunk();
        if (chunk != null) {
            var state = TimeWalk.worldState(chunk.getWorld());
            if (state != null) {
                state.rewind().chunkSent(entry);
            }
        }
    }
}
