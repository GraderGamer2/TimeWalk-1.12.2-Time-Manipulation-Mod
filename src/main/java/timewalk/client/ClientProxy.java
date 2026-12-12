package timewalk.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityItem;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import timewalk.CommonProxy;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.TemporalMode;
import timewalk.item.TemporalWatch;
import timewalk.mixin.EntityItemAccess;
import timewalk.net.TemporalNetwork;

public final class ClientProxy extends CommonProxy {
    private TemporalNetwork.Status status = new TemporalNetwork.Status();
    private String label;
    private boolean showingSelection;

    @Override
    public void preInit() {
        MinecraftForge.EVENT_BUS.register(this);
        if (Minecraft.getMinecraft().getResourceManager() instanceof IReloadableResourceManager resources) {
            resources.registerReloadListener(manager -> label = null);
        }
    }

    @Override
    public void onStatus(TemporalNetwork.Status status) {
        this.status = status;
        label = null;
        ClientTimeline.accept(status);
    }

    @Override
    public void onRewindMotion(TemporalNetwork.Motion motion) {
        Minecraft game = Minecraft.getMinecraft();
        if (game.world == null || motion.dimension != game.world.provider.getDimension() || !ClientTimeline.receivesMotion()) {
            return;
        }
        for (TemporalNetwork.Pose pose : motion.poses) {
            Entity entity = game.world.getEntityByID(pose.entityId());
            if (entity == null || entity == game.player) {
                continue;
            }
            entity.lastTickPosX = entity.prevPosX = entity.posX;
            entity.lastTickPosY = entity.prevPosY = entity.posY;
            entity.lastTickPosZ = entity.prevPosZ = entity.posZ;
            entity.prevRotationYaw = entity.rotationYaw;
            entity.prevRotationPitch = entity.rotationPitch;
            entity.setPosition(pose.x(), pose.y(), pose.z());
            entity.rotationYaw = pose.yaw();
            entity.rotationPitch = pose.pitch();
            if (pose.animationTicks() != TemporalNetwork.Pose.NO_ANIMATION) {
                if (entity instanceof EntityLivingBase living) {
                    living.deathTime = pose.animationTicks();
                } else if (entity instanceof EntityItem item) {
                    ((EntityItemAccess) item).timewalk$setAge(pose.animationTicks());
                }
            }
            ClientTimeline.notePose(entity);
        }
    }

    @SubscribeEvent
    public void model(ModelRegistryEvent event) {
        ModelLoader.setCustomModelResourceLocation(TemporalWatch.ITEM, 0,
            new net.minecraft.client.renderer.block.model.ModelResourceLocation(TemporalWatch.ID, "inventory"));
    }

    @SubscribeEvent
    public void disconnected(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        Minecraft.getMinecraft().addScheduledTask(() -> onStatus(new TemporalNetwork.Status()));
    }

    @SubscribeEvent
    public void configChanged(ConfigChangedEvent.OnConfigChangedEvent event) {
        if (TimeWalk.ID.equals(event.getModID())) {
            ConfigManager.sync(TimeWalk.ID, Config.Type.INSTANCE);
            var game = Minecraft.getMinecraft();
            var integrated = game.getIntegratedServer();
            if (integrated != null) {
                integrated.addScheduledTask(() -> {
                    var state = TimeWalk.state(integrated);
                    if (state != null) {
                        state.syncAll();
                    }
                });
            }
        }
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        Minecraft game = Minecraft.getMinecraft();
        if (event.phase == TickEvent.Phase.START && game.world != null && !game.isGamePaused()) {
            ClientTimeline.tick();
        }
    }

    @SubscribeEvent
    public void renderWatch(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.HOTBAR) {
            return;
        }
        Minecraft game = Minecraft.getMinecraft();
        if (game.player == null || game.gameSettings.hideGUI || game.player.isSpectator()) {
            return;
        }
        boolean holdingWatch = TemporalWatch.isReadyToUse(game.player);
        if (!holdingWatch && status.mode == TemporalMode.NORMAL) {
            return;
        }
        if (label == null || holdingWatch != showingSelection) {
            label = watchLabel(holdingWatch);
            showingSelection = holdingWatch;
        }
        int width = game.fontRenderer.getStringWidth(label);
        int x = (event.getResolution().getScaledWidth() - width) / 2;
        int y = event.getResolution().getScaledHeight() - 84;
        game.fontRenderer.drawStringWithShadow(label, x, y, 0xFFFFFF);
    }

    private String watchLabel(boolean holdingWatch) {
        if (status.mode == TemporalMode.PREPARING_REWIND) {
            return I18n.format("timewalk.hud.preparing_rewind");
        }
        if (status.mode == TemporalMode.NORMAL) {
            return I18n.format("timewalk.hud.ready", modeLabel(status.selectedMode, status.selectedSpeed));
        }
        String active = status.mode == TemporalMode.REWINDING ? I18n.format("timewalk.hud.rewinding")
            : I18n.format("timewalk.hud.active", modeLabel(status.mode, status.speed));
        if (status.mode == TemporalMode.STOPPED && status.stopSecondsRemaining > 0) {
            active = I18n.format("timewalk.hud.countdown", active, status.stopSecondsRemaining);
        }
        if (holdingWatch && (status.mode != status.selectedMode || status.speed != status.selectedSpeed)) {
            String ready = I18n.format("timewalk.hud.ready", modeLabel(status.selectedMode, status.selectedSpeed));
            return I18n.format("timewalk.hud.active_and_ready", active, ready);
        }
        return active;
    }

    private static String modeLabel(TemporalMode mode, int speed) {
        return switch (mode) {
            case SLOWED -> I18n.format("timewalk.mode.slowed", TimeWalkConfig.formatMultiplier(speed));
            case ACCELERATED -> I18n.format("timewalk.mode.accelerated", TimeWalkConfig.formatMultiplier(speed));
            case STOPPED -> I18n.format("timewalk.mode.stopped");
            case REWINDING -> I18n.format("timewalk.mode.rewinding");
            case PREPARING_REWIND -> I18n.format("timewalk.hud.preparing_rewind");
            case NORMAL -> I18n.format("timewalk.mode.normal");
        };
    }
}
