package timewalk.item;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.network.play.server.SPacketSoundEffect;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import timewalk.TimeWalk;

@Mod.EventBusSubscriber(modid = TimeWalk.ID)
public final class TemporalWatch extends Item {
    public static final ResourceLocation ID = new ResourceLocation(TimeWalk.ID, "temporal_watch");
    public static final Item ITEM = new TemporalWatch();
    private static final ResourceLocation CHIME_ID = new ResourceLocation(TimeWalk.ID, "watch.chime");
    private static final SoundEvent CHIME = new SoundEvent(CHIME_ID).setRegistryName(CHIME_ID);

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

    @SubscribeEvent
    public static void registerSound(RegistryEvent.Register<SoundEvent> event) {
        event.getRegistry().register(CHIME);
    }

    public static void playChime(EntityPlayerMP player) {
        player.connection.sendPacket(new SPacketSoundEffect(CHIME, SoundCategory.PLAYERS,
            player.posX, player.posY, player.posZ, 0.75F, 1.0F));
    }

    public static boolean isReadyToUse(EntityPlayer player) {
        var main = player.getHeldItemMainhand();
        return main.getItem() == ITEM || (main.isEmpty() && player.getHeldItemOffhand().getItem() == ITEM);
    }
}
