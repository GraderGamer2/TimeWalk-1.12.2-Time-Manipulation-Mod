package timewalk.client;

import net.minecraftforge.fml.client.DefaultGuiFactory;
import timewalk.TimeWalk;

public final class TimeWalkConfigGui extends DefaultGuiFactory {
    public TimeWalkConfigGui() {
        super(TimeWalk.ID, "TimeWalk");
    }
}
