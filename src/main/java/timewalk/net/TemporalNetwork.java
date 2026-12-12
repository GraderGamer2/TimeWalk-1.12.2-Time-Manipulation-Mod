package timewalk.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;
import timewalk.item.WatchAction;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class TemporalNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(TimeWalk.ID);
    private static final WatchAction[] WATCH_ACTIONS = WatchAction.values();
    private static final TemporalMode[] MODES = TemporalMode.values();
    private static final int POSE_BYTES = 36;
    private static final int ANIMATED_POSE_BYTES = POSE_BYTES + Integer.BYTES;
    private static final int POSE_LIMIT = 2048;

    private TemporalNetwork() {}

    public static void register() {
        CHANNEL.registerMessage(ControlHandler.class, Control.class, 3, Side.SERVER);
        CHANNEL.registerMessage(StatusHandler.class, Status.class, 1, Side.CLIENT);
        CHANNEL.registerMessage(MotionHandler.class, Motion.class, 2, Side.CLIENT);
    }

    public static final class Control implements IMessage {
        private WatchAction action;

        public Control() {}

        public Control(WatchAction action) {
            this.action = action;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            if (buf.readableBytes() == 1) {
                int value = buf.readUnsignedByte();
                if (value < WATCH_ACTIONS.length) {
                    action = WATCH_ACTIONS[value];
                }
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeByte(action.ordinal());
        }
    }

    public static final class ControlHandler implements IMessageHandler<Control, IMessage> {
        @Override
        public IMessage onMessage(Control message, MessageContext context) {
            if (message.action == null) {
                return null;
            }
            EntityPlayerMP player = context.getServerHandler().player;
            WorldServer world = player.getServerWorld();
            world.addScheduledTask(() -> {
                TemporalServer state = TimeWalk.state(world.getMinecraftServer());
                if (state != null && player.getServerWorld() == world
                    && state.server().getPlayerList().getPlayerByUUID(player.getUniqueID()) == player) {
                    state.useWatch(player, message.action);
                }
            });
            return null;
        }
    }

    public static final class Status implements IMessage {
        public TemporalMode mode = TemporalMode.NORMAL;
        public UUID owner;
        public boolean immune;
        public int speed = 100;
        public TemporalMode selectedMode = TemporalMode.STOPPED;
        public int selectedSpeed = 100;
        public int stopSecondsRemaining = -1;

        public Status() {}

        public Status(TemporalMode mode, UUID owner, boolean immune, int speed, TemporalMode selectedMode,
                      int selectedSpeed, int stopSecondsRemaining) {
            this.mode = mode;
            this.owner = owner;
            this.immune = immune;
            this.speed = speed;
            this.selectedMode = selectedMode;
            this.selectedSpeed = selectedSpeed;
            this.stopSecondsRemaining = stopSecondsRemaining;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            if (!buf.isReadable(5)) {
                return;
            }
            int id = buf.readUnsignedByte();
            boolean hasOwner = buf.readBoolean();
            if (hasOwner && !buf.isReadable(19)) {
                return;
            }
            mode = id < MODES.length ? MODES[id] : TemporalMode.NORMAL;
            if (hasOwner) {
                owner = new UUID(buf.readLong(), buf.readLong());
            }
            immune = buf.readBoolean();
            speed = Math.max(5, Math.min(200, buf.readUnsignedByte()));
            buf.skipBytes(1); // Previous versions sent rewind speed here.
            if (buf.isReadable(2)) {
                int selection = buf.readUnsignedByte();
                selectedMode = selection > 0 && selection < MODES.length ? MODES[selection] : TemporalMode.STOPPED;
                selectedSpeed = Math.max(10, Math.min(200, buf.readUnsignedByte()));
            }
            if (buf.isReadable(2)) {
                stopSecondsRemaining = buf.readShort();
            }
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeByte(mode.ordinal());
            buf.writeBoolean(owner != null);
            if (owner != null) {
                buf.writeLong(owner.getMostSignificantBits());
                buf.writeLong(owner.getLeastSignificantBits());
            }
            buf.writeBoolean(immune);
            buf.writeByte(speed);
            buf.writeByte(100); // Keep the former rewind-speed field at the fixed 1× rate.
            buf.writeByte(selectedMode.ordinal());
            buf.writeByte(selectedSpeed);
            buf.writeShort(stopSecondsRemaining);
        }
    }

    public static final class StatusHandler implements IMessageHandler<Status, IMessage> {
        @Override
        public IMessage onMessage(Status message, MessageContext context) {
            FMLCommonHandler.instance().getWorldThread(context.netHandler)
                .addScheduledTask(() -> TimeWalk.proxy.onStatus(message));
            return null;
        }
    }

    public record Pose(int entityId, double x, double y, double z, float yaw, float pitch, int animationTicks) {
        public static final int NO_ANIMATION = Integer.MIN_VALUE;

        public Pose(Entity entity) {
            this(entity.getEntityId(), entity.posX, entity.posY, entity.posZ, entity.rotationYaw, entity.rotationPitch,
                entity instanceof EntityLivingBase living ? living.deathTime
                    : entity instanceof EntityItem item ? item.getAge() : NO_ANIMATION);
        }
    }

    public static final class Motion implements IMessage {
        public int dimension;
        public List<Pose> poses = List.of();

        public Motion() {}

        public Motion(int dimension, List<Pose> poses) {
            this.dimension = dimension;
            this.poses = poses;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            if (buf.readableBytes() < 6) {
                return;
            }
            dimension = buf.readInt();
            int count = buf.readUnsignedShort();
            int bytes = buf.readableBytes();
            boolean animated = bytes == count * ANIMATED_POSE_BYTES;
            if (count > POSE_LIMIT || !animated && bytes != count * POSE_BYTES) {
                return;
            }
            List<Pose> decoded = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                decoded.add(new Pose(buf.readInt(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readFloat(), animated ? buf.readInt() : Pose.NO_ANIMATION));
            }
            poses = decoded;
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeShort(poses.size());
            boolean animated = poses.stream().anyMatch(pose -> pose.animationTicks() != Pose.NO_ANIMATION);
            for (Pose pose : poses) {
                buf.writeInt(pose.entityId());
                buf.writeDouble(pose.x());
                buf.writeDouble(pose.y());
                buf.writeDouble(pose.z());
                buf.writeFloat(pose.yaw());
                buf.writeFloat(pose.pitch());
                if (animated) {
                    buf.writeInt(pose.animationTicks());
                }
            }
        }
    }

    public static final class MotionHandler implements IMessageHandler<Motion, IMessage> {
        @Override
        public IMessage onMessage(Motion message, MessageContext context) {
            FMLCommonHandler.instance().getWorldThread(context.netHandler)
                .addScheduledTask(() -> TimeWalk.proxy.onRewindMotion(message));
            return null;
        }
    }

    public static void sendMotion(WorldServer world, List<Pose> poses) {
        int dimension = world.provider.getDimension();
        for (int start = 0; start < poses.size(); start += POSE_LIMIT) {
            int end = Math.min(start + POSE_LIMIT, poses.size());
            CHANNEL.sendToDimension(new Motion(dimension, poses.subList(start, end)), dimension);
        }
    }
}
