package timewalk.mixin;

import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PlayerControllerMP.class)
public interface PlayerControllerAccess {
    @Invoker("syncCurrentPlayItem")
    void timewalk$syncCurrentPlayItem();
}
