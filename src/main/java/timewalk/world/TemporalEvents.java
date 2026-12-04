package timewalk.world;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import net.minecraftforge.event.CommandEvent;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.EntityItemPickupEvent;
import net.minecraftforge.event.entity.player.PlayerPickupXpEvent;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;

public final class TemporalEvents {
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void startTick(TickEvent.ServerTickEvent event) {
        TemporalServer state = TimeWalk.state(FMLCommonHandler.instance().getMinecraftServerInstance());
        if (state != null && event.phase == TickEvent.Phase.START) {
            state.onTickStart();
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void endTick(TickEvent.ServerTickEvent event) {
        TemporalServer state = TimeWalk.state(FMLCommonHandler.instance().getMinecraftServerInstance());
        if (state != null && event.phase == TickEvent.Phase.END) {
            state.onTickEnd();
        }
    }

    @SubscribeEvent
    public void playerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.player instanceof EntityPlayerMP player) {
            TemporalServer state = TimeWalk.state(player.getServer());
            if (state != null) {
                state.rewind().boundary("timewalk.history.topology");
                state.sync(player);
            }
        }
    }

    @SubscribeEvent
    public void playerLeaves(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.player instanceof EntityPlayerMP player) {
            TemporalServer state = TimeWalk.state(player.getServer());
            if (state != null) {
                state.playerLeft(player);
            }
        }
    }

    @SubscribeEvent
    public void playerChangesDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        playerLeavesWorld(event.player);
    }

    @SubscribeEvent
    public void playerRespawns(PlayerEvent.PlayerRespawnEvent event) {
        playerLeavesWorld(event.player);
    }

    private void playerLeavesWorld(net.minecraft.entity.player.EntityPlayer player) {
        if (player instanceof EntityPlayerMP serverPlayer) {
            TemporalServer state = TimeWalk.state(serverPlayer.getServer());
            if (state != null) {
                state.playerLeft(serverPlayer);
                state.sync(serverPlayer);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void chunkLoads(ChunkEvent.Load event) {
        var state = TimeWalk.worldState(event.getWorld());
        if (state != null) {
            state.rewind().chunkChanged(event.getChunk(), true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void chunkUnloads(ChunkEvent.Unload event) {
        var state = TimeWalk.worldState(event.getWorld());
        if (state != null) {
            state.rewind().chunkChanged(event.getChunk(), false);
        }
    }

    @SubscribeEvent
    public void worldLoads(WorldEvent.Load event) {
        var state = TimeWalk.worldState(event.getWorld());
        if (state != null) {
            state.rewind().boundary("timewalk.history.topology");
        }
    }

    @SubscribeEvent
    public void worldUnloads(WorldEvent.Unload event) {
        if (event.getWorld() instanceof WorldServer world) {
            TemporalServer state = TimeWalk.worldState(world);
            if (state != null) {
                state.worldUnloaded(world);
            }
        }
    }

    @SubscribeEvent
    public void entityJoins(EntityJoinWorldEvent event) {
        var state = TimeWalk.worldState(event.getWorld());
        if (state != null) {
            state.onSpawn(event.getEntity());
        }
    }

    @SubscribeEvent
    public void playerDies(LivingDeathEvent event) {
        if (event.getEntityLiving() instanceof EntityPlayerMP player) {
            playerLeavesWorld(player);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void itemPickup(EntityItemPickupEvent event) {
        if (event.getEntityPlayer() instanceof EntityPlayerMP player) {
            var state = TimeWalk.state(player.getServer());
            if (state != null && state.blocksInteraction(player)) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void xpPickup(PlayerPickupXpEvent event) {
        if (event.getEntityPlayer() instanceof EntityPlayerMP player) {
            var state = TimeWalk.state(player.getServer());
            if (state != null && state.blocksInteraction(player)) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void attack(LivingAttackEvent event) {
        var target = event.getEntityLiving();
        if (target.world instanceof WorldServer world) {
            TemporalServer state = TimeWalk.worldState(world);
            if (state != null && (state.mode() == TemporalMode.REWINDING
                || (state.shouldDeferDamage(target) && state.defer(world,
                    new DeferredUpdate.Attack(target.getUniqueID(), event.getSource(), event.getAmount()))))) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent
    public void command(CommandEvent event) {
        TemporalServer state = TimeWalk.state(event.getSender().getServer());
        if (state == null || event.getCommand() instanceof TemporalCommand) {
            return;
        }
        if (state.mode() == TemporalMode.REWINDING) {
            event.setCanceled(true);
        } else {
            state.rewind().boundary("timewalk.history.command");
        }
    }
}
