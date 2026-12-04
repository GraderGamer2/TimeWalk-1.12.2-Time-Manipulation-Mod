package timewalk.item;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import timewalk.TimeWalk;

@Mod.EventBusSubscriber(modid = TimeWalk.ID)
public final class TemporalWatch extends Item {
    public static final ResourceLocation ID = new ResourceLocation(TimeWalk.ID, "temporal_watch");
    public static final Item ITEM = new TemporalWatch();

    private TemporalWatch() {
        setRegistryName(ID);
        setTranslationKey("timewalk.temporal_watch");
        setCreativeTab(CreativeTabs.TOOLS);
        setMaxStackSize(1);
    }

    @SubscribeEvent
    public static void register(RegistryEvent.Register<Item> event) {
        event.getRegistry().register(ITEM);
    }

    public static boolean isReadyToUse(EntityPlayer player) {
        var main = player.getHeldItemMainhand();
        return main.getItem() == ITEM || (main.isEmpty() && player.getHeldItemOffhand().getItem() == ITEM);
    }
}
