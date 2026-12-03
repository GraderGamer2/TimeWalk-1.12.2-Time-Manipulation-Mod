package timewalk.item;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumHand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import timewalk.TimeWalk;
import timewalk.engine.TemporalAction;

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

    @Override
    public ActionResult<ItemStack> onItemRightClick(World world, EntityPlayer player, EnumHand hand) {
        ItemStack stack = player.getHeldItem(hand);
        if (player instanceof EntityPlayerMP serverPlayer) {
            var state = TimeWalk.state(serverPlayer.getServer());
            if (state != null && !state.blocksInteraction(serverPlayer)) {
                state.request(serverPlayer, player.isSneaking() ? TemporalAction.TOGGLE_SLOW : TemporalAction.TOGGLE_STOP);
            }
        }
        return new ActionResult<>(EnumActionResult.SUCCESS, stack);
    }
}
