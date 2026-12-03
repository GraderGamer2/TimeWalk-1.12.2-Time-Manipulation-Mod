package timewalk.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import org.lwjgl.input.Keyboard;
import timewalk.CommonProxy;
import timewalk.TimeWalk;
import timewalk.engine.TemporalAction;
import timewalk.item.TemporalWatch;
import timewalk.net.TemporalNetwork;

public final class ClientProxy extends CommonProxy {
    private static final String CATEGORY = "key.categories.timewalk";
    private final KeyBinding stopKey = new KeyBinding("key.timewalk.stop", KeyConflictContext.IN_GAME, Keyboard.KEY_G, CATEGORY);
    private final KeyBinding slowKey = new KeyBinding("key.timewalk.slow", KeyConflictContext.IN_GAME, Keyboard.KEY_H, CATEGORY);
    private final KeyBinding rewindKey = new KeyBinding("key.timewalk.rewind", KeyConflictContext.IN_GAME, Keyboard.KEY_J, CATEGORY);
    private final KeyBinding fastKey = new KeyBinding("key.timewalk.fast", KeyConflictContext.IN_GAME, Keyboard.KEY_K, CATEGORY);
    private boolean held;
    private int refresh;

    @Override
    public void preInit() {
        ClientRegistry.registerKeyBinding(stopKey);
        ClientRegistry.registerKeyBinding(slowKey);
        ClientRegistry.registerKeyBinding(rewindKey);
        ClientRegistry.registerKeyBinding(fastKey);
        MinecraftForge.EVENT_BUS.register(this);
    }

    @Override
    public void onStatus(TemporalNetwork.Status status) {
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
        Minecraft.getMinecraft().addScheduledTask(() -> {
            ClientTimeline.clear();
            held = false;
            refresh = 0;
        });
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
        if (event.phase == TickEvent.Phase.START) {
            if (game.world != null && !game.isGamePaused()) {
                ClientTimeline.tick();
            }
            return;
        }
        if (game.world == null || game.player == null || game.getConnection() == null) {
            held = false;
            return;
        }
        if (game.currentScreen == null) {
            while (stopKey.isPressed()) {
                send(TemporalAction.TOGGLE_STOP);
            }
            while (slowKey.isPressed()) {
                send(TemporalAction.TOGGLE_SLOW);
            }
            while (fastKey.isPressed()) {
                send(TemporalAction.TOGGLE_FAST);
            }
        }
        boolean pressed = game.currentScreen == null && rewindKey.isKeyDown();
        if (pressed && !held) {
            send(TemporalAction.HOLD_REWIND);
            refresh = 0;
        } else if (pressed && ClientTimeline.rewinding() && ++refresh >= 10) {
            send(TemporalAction.HOLD_REWIND);
            refresh = 0;
        } else if (!pressed && held) {
            send(TemporalAction.RELEASE_REWIND);
        }
        held = pressed;
    }

    private void send(TemporalAction action) {
        TemporalNetwork.CHANNEL.sendToServer(new TemporalNetwork.Control(action));
    }
}
