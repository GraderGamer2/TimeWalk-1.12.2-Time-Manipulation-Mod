package timewalkprobe;

import com.sun.management.ThreadMXBean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.passive.EntityPig;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import timewalk.TimeWalk;
import timewalk.config.TimeWalkConfig;
import timewalk.engine.TemporalMode;
import timewalk.item.TemporalWatch;
import timewalk.item.WatchAction;
import timewalk.item.WatchSelection;
import timewalk.world.TemporalServer;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Isolated integration test. Never package this mod inside TimeWalk. */
@Mod(modid = "timewalkprobe", name = "TimeWalk test", version = "1", dependencies = "required-after:timewalk")
public final class Probe {
    private static final int WARM = 800, N = 1600;
    private final List<EntityPig> pigs = new ArrayList<>();
    private final List<BlockPos> chests = new ArrayList<>();
    private final long[] wall = new long[N], bytes = new long[N], cpu = new long[N];
    private final ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private volatile String testFolder;
    private volatile boolean done;
    private volatile UUID clientPig;
    private boolean checkedTemperature;
    private int tick, prepare, play, bench;
    private long start;
    private BlockPos origin, fire, edit, tile;
    private EntityLiving mob;
    private UUID dropped;
    private UUID minedDrop;
    private Set<Long> loadedBefore;
    private boolean clearedWhileRewinding;
    private EntityPlayerMP player;
    private WorldServer world;
    private TemporalServer state;
    private double oldX;

    @Mod.EventHandler
    public void init(FMLPreInitializationEvent event) {
        if (Boolean.getBoolean("timewalk.benchmark")) {
            MinecraftForge.EVENT_BUS.register(this);
        }
    }

    @SubscribeEvent
    public void client(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (testFolder == null && mc.currentScreen instanceof GuiMainMenu) {
            testFolder = "Probe-" + UUID.randomUUID();
            mc.launchIntegratedServer(testFolder, "TimeWalk test",
                new WorldSettings(86420312L, GameType.CREATIVE, false, false, WorldType.FLAT).enableCommands());
        }
        var check = clientPig;
        if (check != null && mc.world != null) {
            EntityPig pig = null;
            for (var entity : mc.world.loadedEntityList) {
                if (entity instanceof EntityPig found && check.equals(entity.getUniqueID())) {
                    pig = found;
                    break;
                }
            }
            log("client revived=" + (pig != null && pig.isEntityAlive() && pig.deathTime == 0)
                + " deathTime=" + (pig == null ? "absent" : pig.deathTime));
            clientPig = null;
        }
        if (done) mc.shutdown();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tick(TickEvent.ServerTickEvent event) {
        if (done || testFolder == null || event.phase != TickEvent.Phase.END) return;
        var server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null || !testFolder.equals(server.getFolderName()) || server.getPlayerList().getPlayers().isEmpty()) return;
        player = server.getPlayerList().getPlayers().getFirst();
        world = player.getServerWorld();
        state = TimeWalk.state(server);
        try {
            run(++tick);
        } catch (Exception failure) {
            log("FAIL " + failure);
            failure.printStackTrace();
            done = true;
        }
    }

    private static void log(String message) {
        System.out.println("TWTEST " + message);
    }

    private void activate(TemporalMode mode) {
        player.inventory.currentItem = 0;
        new WatchSelection(mode, TimeWalkConfig.FastMultiplier.X2_0, TimeWalkConfig.SlowMultiplier.X0_3).save(player);
        state.useWatch(player, WatchAction.ACTIVATE);
        log("selected=" + mode + " now=" + state.mode() + " reason=" + state.rewind().reason());
        start = world.getTotalWorldTime();
    }

    private void setup() {
        origin = new BlockPos(player.posX, 4, player.posZ);
        fire = origin.add(2, 0, 0);
        edit = origin.add(3, 0, 0);
        tile = origin.add(4, 0, 0);
        for (Entity entity : List.copyOf(world.loadedEntityList)) {
            if (entity != player) entity.setDead();
        }
        player.inventory.setInventorySlotContents(0, new ItemStack(TemporalWatch.ITEM));
        player.sendContainerToPlayer(player.inventoryContainer);
        for (int i = 0; i < 24; i++) {
            var pig = new EntityPig(world);
            pig.setNoAI(true);
            pig.setPosition(origin.getX() + 3 + i % 6 * 2, 4, origin.getZ() + 3 + i / 6 * 2);
            if (!world.spawnEntity(pig)) throw new IllegalStateException("Pig spawn failed");
            pigs.add(pig);
        }
        for (int i = 0; i < 32; i++) {
            BlockPos pos = origin.add(-12 + i % 8 * 2, 0, -10 + i / 8 * 2);
            world.setBlockState(pos, Blocks.CHEST.getDefaultState(), 2);
            var chest = (TileEntityChest) world.getTileEntity(pos);
            for (int j = 0; j < 12; j++) chest.setInventorySlotContents(j, new ItemStack(Items.APPLE, 1 + j));
            chests.add(pos);
        }
        for (int i = 0; i < 256; i++) {
            world.scheduleBlockUpdate(origin.add(-8 + i % 16, -1, -8 + i / 16), Blocks.GRASS, 5000 + i, i % 4);
        }
        log("caps=" + player.writeToNBT(new NBTTagCompound()).getCompoundTag("ForgeCaps").getKeySet());
    }

    private void measure() {
        long id = Thread.currentThread().threadId();
        var chest = (TileEntityChest) world.getTileEntity(chests.getFirst());
        for (int i = 0; i < 16; i++, bench++) {
            for (var pig : pigs) pig.ticksExisted++;
            world.setBlockState(edit, (bench % 2 == 0 ? Blocks.STONE : Blocks.DIRT).getDefaultState(), 2);
            chest.setInventorySlotContents(0, new ItemStack(Items.APPLE, bench % 32 + 1));
            int chunks = world.getChunkProvider().loadedChunks.size();
            long b = bean.getThreadAllocatedBytes(id);
            long c = bean.getCurrentThreadCpuTime();
            long a = System.nanoTime();
            state.rewind().record();
            long elapsed = System.nanoTime() - a;
            long cost = bean.getCurrentThreadCpuTime() - c;
            long allocated = bean.getThreadAllocatedBytes(id) - b;
            if (chunks != world.getChunkProvider().loadedChunks.size() || !state.rewind().available()) {
                throw new IllegalStateException("Invalid recorder sample " + state.rewind().reason());
            }
            if (bench >= WARM) {
                wall[bench - WARM] = elapsed;
                cpu[bench - WARM] = cost;
                bytes[bench - WARM] = allocated;
            }
        }
        if (bench == WARM + N) {
            Arrays.sort(wall);
            Arrays.sort(bytes);
            Arrays.sort(cpu);
            log("record ns median=" + wall[N / 2] + " p95=" + wall[N * 95 / 100] + " cpu=" + cpu[N / 2]
                + " B/op=" + bytes[N / 2] + " n=" + N + " entities=" + world.loadedEntityList.size()
                + " tiles=" + world.loadedTileEntityList.size());
        }
    }

    private void run(int t) throws Exception {
        switch (t) {
            case 1 -> {
                world.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
                world.getGameRules().setOrCreateGameRule("doFireTick", "false");
                TimeWalkConfig.rewind.historyMiB = 512;
                log("started distance=" + state.server().getPlayerList().getViewDistance());
            }
            case 55 -> setup();
            case 90 -> activate(TemporalMode.STOPPED);
            case 110 -> checkSpeed(0, TemporalMode.SLOWED);
            case 130 -> checkSpeed(6, TemporalMode.ACCELERATED);
            case 150 -> checkSpeed(40, TemporalMode.STOPPED);
            case 305 -> {
                state.resume();
                world.setBlockState(edit, Blocks.GRASS.getDefaultState(), 2);
                world.setBlockState(fire.down(), Blocks.NETHERRACK.getDefaultState());
                world.setBlockState(fire, Blocks.FIRE.getDefaultState());
                player.inventory.setInventorySlotContents(2, new ItemStack(Items.APPLE, 3));
                player.inventory.setInventorySlotContents(3, new ItemStack(Items.APPLE).setStackDisplayName("before"));
                pigs.get(1).getEntityData().setInteger("test", 17);
                state.rewind().resetView();
            }
            case 345 -> {
                removeItems();
                pigs.getFirst().setDead();
                pigs.get(1).getEntityData().setInteger("test", 29);
                player.inventory.getStackInSlot(3).setStackDisplayName("after");
                var item = new EntityItem(world, edit.getX() + .5, 5, edit.getZ() + .5, new ItemStack(Items.DIAMOND));
                world.spawnEntity(item);
                dropped = item.getUniqueID();
            }
            case 380, 555 -> activate(TemporalMode.REWINDING);
            case 480 -> {
                report("vanilla", pigs.getFirst());
                var bunny = new ResourceLocation("mocreatures", "bunny");
                if (!ForgeRegistries.ENTITIES.containsKey(bunny)
                    || !ForgeRegistries.BLOCKS.containsKey(new ResourceLocation("simpledifficulty", "heater"))
                    || !ForgeRegistries.BLOCKS.containsKey(new ResourceLocation("simpledifficulty", "campfire"))) {
                    log("Modded fixtures missing, stopping after vanilla test");
                    done = true;
                    return;
                }
                mob = (EntityLiving) EntityList.createEntityByIDFromName(bunny, world);
                mob.setNoAI(true);
                mob.setPosition(origin.getX() + 4, 4, origin.getZ() + 2);
                if (!world.spawnEntity(mob)) throw new IllegalStateException("Bunny spawn failed");
                TimeWalkConfig.rewind.temporalImmunity = false;
                oldX = player.posX;
                state.rewind().resetView();
            }
            case 500 -> {
                log("mob available=" + state.rewind().available() + " " + state.rewind().reason());
                var block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation("simpledifficulty", "campfire"));
                world.setBlockState(tile, block.getDefaultState());
                world.scheduleBlockUpdate(tile, block, 1200, 0);
            }
            case 530 -> {
                log("campfire available=" + state.rewind().available() + " " + state.rewind().reason());
                removeItems();
                player.connection.setPlayerLocation(oldX - 2, player.posY, player.posZ, 20, 15);
                world.setBlockToAir(tile);
                mob.setDead();
            }
            case 675 -> {
                report("modded", mob);
                log("returned=" + (Math.abs(player.posX - oldX) < 0.01) + " campfire=" + world.getBlockState(tile)
                    + " scheduled=" + world.isUpdateScheduled(tile, ForgeRegistries.BLOCKS.getValue(
                        new ResourceLocation("simpledifficulty", "campfire"))));
                world.setBlockState(tile, ForgeRegistries.BLOCKS.getValue(
                    new ResourceLocation("simpledifficulty", "heater")).getDefaultState());
                world.getTileEntity(tile).getTileData().setInteger("probe", 123);
                log("heater=" + world.getTileEntity(tile) + " thirst=" + thirst() + " temperature=" + temperature());
                state.rewind().resetView();
            }
            case 715 -> {
                log("heater available=" + state.rewind().available() + " " + state.rewind().reason());
                world.setBlockToAir(tile);
                var api = Class.forName("com.charles445.simpledifficulty.api.SDCapabilities");
                var thirst = api.getMethod("getThirstData", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
                thirst.getClass().getMethod("setThirstLevel", int.class).invoke(thirst, 6);
                var temp = temperatureData();
                temp.getClass().getMethod("setTemperatureLevel", int.class).invoke(temp, 7);
                log("thirst changed=" + thirst() + " temperature=" + temperature());
            }
            case 735 -> activate(TemporalMode.REWINDING);
            case 835 -> {
                var heater = world.getTileEntity(tile);
                log("heater restored=" + heater + " stored=" + (heater == null ? 0 : heater.getTileData().getInteger("probe"))
                    + " thirst=" + thirst() + " play=" + play);
                if (ForgeRegistries.ITEMS.getKeys().stream().anyMatch(key -> "universalcoins".equals(key.getNamespace()))) {
                    var data = Class.forName("universalcoins.util.UCWorldData").getMethod("getInstance").invoke(null);
                    ((net.minecraft.world.storage.WorldSavedData) data).markDirty();
                    log("ledger available=" + state.rewind().available() + " reason=" + state.rewind().reason());
                }
            }
            case 840 -> checkExternal("drzhark.mocreatures.entity.tameable.MoCPetMapData", "mocreatures");
            case 845 -> checkExternal("zmaster587.advancedRocketry.wirelessdata.WirelessNetworkSavedData",
                "advancedRocketryWirelessNetworks");
            case 850 -> {
                log("recovered=" + state.rewind().available());
                TimeWalkConfig.stop.durationSeconds = 1;
                activate(TemporalMode.STOPPED);
            }
            case 870 -> {
                log("timed stop end=" + state.mode());
                state.rewind().resetView();
                play = prepare = 0;
            }
            case 895 -> {
                var pig = pigs.get(2);
                pig.setHealth(0);
                var chest = (TileEntityChest) world.getTileEntity(chests.get(1));
                chest.getStackInSlot(8).shrink(4);
                chest.setInventorySlotContents(4, ItemStack.EMPTY);
            }
            case 940 -> {
                log("dead pig removed=" + (world.getEntityFromUuid(pigs.get(2).getUniqueID()) == null));
                activate(TemporalMode.REWINDING);
            }
            case 1040 -> {
                var pig = (EntityPig) world.getEntityFromUuid(pigs.get(2).getUniqueID());
                var chest = (TileEntityChest) world.getTileEntity(chests.get(1));
                log("revived=" + (pig != null && pig.isEntityAlive() && pig.deathTime == 0)
                    + " counts=" + chest.getStackInSlot(8).getCount() + "," + chest.getStackInSlot(4).getCount()
                    + " play=" + play);
                clientPig = pigs.get(2).getUniqueID();
            }
            case 1080 -> {
                if (clientPig != null) throw new IllegalStateException("Client did not check the revived pig");
                player.setGameType(GameType.SURVIVAL);
                // Keep the mined drop away from the restored flames and the player's pickup radius.
                world.setBlockToAir(fire);
                edit = origin.add(-4, 0, 0);
                player.inventory.setInventorySlotContents(1, new ItemStack(Items.DIAMOND_PICKAXE));
                world.setBlockState(edit, Blocks.STONE.getDefaultState());
                oldX = player.posX;
                loadedBefore = new HashSet<>(world.getChunkProvider().loadedChunks.keySet());
                state.rewind().resetView();
                play = prepare = 0;
            }
            case 1110 -> {
                player.inventory.currentItem = 1;
                var existing = cobblestoneDrops();
                boolean mined = player.interactionManager.tryHarvestBlock(edit);
                var spawned = cobblestoneDrops();
                spawned.removeAll(existing);
                if (spawned.size() == 1) minedDrop = spawned.iterator().next();
                log("mined=" + mined + " drop=" + (minedDrop != null) + " damage="
                    + player.inventory.getStackInSlot(1).getItemDamage());
                player.inventory.currentItem = 0;
                player.connection.setPlayerLocation(oldX + 48, player.posY, player.posZ, 0, 0);
            }
            case 1150 -> {
                var added = new HashSet<>(world.getChunkProvider().loadedChunks.keySet());
                added.removeAll(loadedBefore);
                log("cobblestone drops=" + cobblestoneDrops().size() + " pickedUp="
                    + player.inventory.hasItemStack(new ItemStack(Blocks.COBBLESTONE)));
                log("travel=" + (player.posX - oldX) + " loaded=" + loadedBefore.size() + "->"
                    + world.getChunkProvider().loadedChunks.size() + " new=" + added.size()
                    + " tracked=" + (minedDrop != null && world.getEntityFromUuid(minedDrop) != null));
                activate(TemporalMode.REWINDING);
            }
            case 1250 -> {
                log("mining restored=" + (world.getBlockState(edit).getBlock() == Blocks.STONE)
                    + " damage=" + player.inventory.getStackInSlot(1).getItemDamage()
                    + " dropGone=" + (minedDrop != null && world.getEntityFromUuid(minedDrop) == null
                        && cobblestoneDrops().isEmpty() && !player.inventory.hasItemStack(new ItemStack(Blocks.COBBLESTONE)))
                    + " returned=" + (Math.abs(player.posX - oldX) < 0.01) + " play=" + play);
                TimeWalkConfig.stop.durationSeconds = 0;
                state.rewind().resetView();
                play = prepare = 0;
            }
            case 1260 -> activate(TemporalMode.STOPPED);
            case 1270 -> world.setBlockState(edit, Blocks.GLOWSTONE.getDefaultState());
            case 1290 -> {
                log("frozen pending=" + state.deferred(world).size());
                activate(TemporalMode.REWINDING);
            }
            case 1360 -> {
                log("frozen restored=" + (world.getBlockState(edit).getBlock() == Blocks.STONE)
                    + " clearedInPlayback=" + clearedWhileRewinding + " play=" + play);
                done = true;
            }
        }
        if (t >= 1290 && state.mode() == TemporalMode.REWINDING && state.deferred(world).isEmpty()) {
            clearedWhileRewinding = true;
        }
        if (t > 735 && play > 0 && !checkedTemperature && state.mode() == TemporalMode.NORMAL) {
            checkedTemperature = true;
            log("after rewind temperature=" + temperature() + " thirst=" + thirst());
        }
        if (t >= 151 && bench < WARM + N) measure();
        if (state.mode() == TemporalMode.PREPARING_REWIND) prepare++;
        if (state.mode() == TemporalMode.REWINDING) play++;
    }

    private Set<UUID> cobblestoneDrops() {
        var drops = new HashSet<UUID>();
        for (var entity : world.loadedEntityList) {
            if (entity instanceof EntityItem item && !item.isDead
                && item.getItem().getItem() == net.minecraft.item.Item.getItemFromBlock(Blocks.COBBLESTONE)) {
                drops.add(item.getUniqueID());
            }
        }
        return drops;
    }

    private void checkExternal(String type, String key) throws ReflectiveOperationException {
        log("recovered=" + state.rewind().available());
        try {
            // Isolated test object. Exercise the dirty notification without writing any account or network.
            var data = (net.minecraft.world.storage.WorldSavedData) Class.forName(type).getConstructor(String.class).newInstance(key);
            data.markDirty();
            log(key + " available=" + state.rewind().available() + " reason=" + state.rewind().reason());
        } catch (ClassNotFoundException absent) {
            log(key + " missing");
        }
    }

    private Object temperatureData() throws ReflectiveOperationException {
        return Class.forName("com.charles445.simpledifficulty.api.SDCapabilities")
            .getMethod("getTemperatureData", net.minecraft.entity.player.EntityPlayer.class).invoke(null, player);
    }

    private int temperature() throws ReflectiveOperationException {
        var data = temperatureData();
        return (int) data.getClass().getMethod("getTemperatureLevel").invoke(data);
    }

    private int thirst() {
        return player.writeToNBT(new NBTTagCompound()).getCompoundTag("ForgeCaps")
            .getCompoundTag("simpledifficulty:thirst").getInteger("thirstLevel");
    }

    private void checkSpeed(int expected, TemporalMode next) {
        long steps = world.getTotalWorldTime() - start;
        log(state.mode() + " steps=" + steps + " expected=" + expected);
        activate(next);
    }

    private void removeItems() {
        world.setBlockToAir(fire);
        world.setBlockToAir(edit);
        player.inventory.setInventorySlotContents(2, ItemStack.EMPTY);
    }

    private void report(String name, Entity target) {
        log(name + " prepare=" + prepare + " play=" + play + " end=" + state.mode()
            + " restored=" + world.getEntityFromUuid(target.getUniqueID()) + " fire=" + world.getBlockState(fire)
            + " fireScheduled=" + world.isUpdateScheduled(fire, Blocks.FIRE) + " edit=" + world.getBlockState(edit) + " item=" + world.getEntityFromUuid(dropped)
            + " inventory=" + player.inventory.getStackInSlot(2) + " name=" + player.inventory.getStackInSlot(3).getDisplayName()
            + " data=" + pigs.get(1).getEntityData().getInteger("test"));
        play = prepare = 0;
    }
}
