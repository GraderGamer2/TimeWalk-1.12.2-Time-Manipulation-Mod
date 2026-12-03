package timewalk.engine;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;

public final class PlayerClock {
    private PlayerClock() {}

    /** Players and the vehicles they occupy share the ordinary tick cadence. */
    public static boolean includes(Entity entity) {
        if (entity instanceof EntityPlayer) {
            return true;
        }
        if (entity.isBeingRidden()) {
            for (Entity passenger : entity.getRecursivePassengers()) {
                if (passenger instanceof EntityPlayer) {
                    return true;
                }
            }
        }
        return false;
    }
}
