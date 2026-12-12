package timewalk;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import timewalk.config.TimeWalkConfig;
import timewalk.net.TemporalNetwork;
import timewalk.world.TemporalCommand;
import timewalk.world.TemporalEvents;
import timewalk.world.TemporalServer;

import java.io.File;

@Mod(modid = TimeWalk.ID, name = "TimeWalk", acceptedMinecraftVersions = "[1.12.2]",
    guiFactory = "timewalk.client.TimeWalkConfigGui")
public final class TimeWalk {
    public static final String ID = "timewalk";
    public static final Logger LOG = LogManager.getLogger("TimeWalk");

    @SidedProxy(clientSide = "timewalk.client.ClientProxy", serverSide = "timewalk.CommonProxy")
    public static CommonProxy proxy;

    private static volatile TemporalServer state;

    public TimeWalk() {
        // Forge loads the annotated config immediately after constructing the mod.
        TimeWalkConfig.migrateLegacy(new File(Loader.instance().getConfigDir(), ID + ".cfg"));
    }

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        TemporalNetwork.register();
        MinecraftForge.EVENT_BUS.register(new TemporalEvents());
        proxy.preInit();
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        state = new TemporalServer(event.getServer());
        event.registerServerCommand(new TemporalCommand());
    }

    @Mod.EventHandler
    public void serverStopping(FMLServerStoppingEvent event) {
        TemporalServer active = state;
        if (active != null) {
            active.finish();
        }
    }

    @Mod.EventHandler
    public void serverStopped(FMLServerStoppedEvent event) {
        state = null;
    }

    public static TemporalServer state(MinecraftServer server) {
        TemporalServer active = state;
        return active != null && active.server() == server ? active : null;
    }

    /** Shared ledgers can own the other side of a local inventory or entity change. */
    public static void savedDataChanged(String name) {
        if ("universalcoins".equals(name) || "advancedRocketryWirelessNetworks".equals(name)
            || "mocreatures".equals(name)) {
            TemporalServer active = state;
            if (active != null && active.server().isCallingFromMinecraftThread()) {
                active.rewind().boundary("timewalk.history.external");
            }
        }
    }

    /** Ordinary ticks need no per-entity or per-tile dimension registry lookup. */
    public static TemporalServer controlledWorld(World world) {
        TemporalServer active = state;
        if (active == null || !(world instanceof WorldServer) || !active.server().isCallingFromMinecraftThread()
            || active.mode() == timewalk.engine.TemporalMode.NORMAL) {
            return null;
        }
        return worldState(world);
    }

    public static TemporalServer worldState(World world) {
        if (!(world instanceof WorldServer serverWorld)) {
            return null;
        }
        MinecraftServer server = serverWorld.getMinecraftServer();
        TemporalServer active = state(server);
        return active != null && server.isCallingFromMinecraftThread()
            && DimensionManager.getWorld(world.provider.getDimension()) == serverWorld ? active : null;
    }
}
