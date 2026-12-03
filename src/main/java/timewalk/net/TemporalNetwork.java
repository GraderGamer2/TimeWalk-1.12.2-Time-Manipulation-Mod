package timewalk.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.Entity;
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
import timewalk.engine.TemporalAction;
import timewalk.engine.TemporalMode;
import timewalk.world.TemporalServer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class TemporalNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(TimeWalk.ID);
    private static final TemporalAction[] ACTIONS = TemporalAction.values();
    private static final TemporalMode[] MODES = TemporalMode.values();
    private static final int POSE_BYTES = 36;
    private static final int POSE_LIMIT = 2048;

    private TemporalNetwork() {}

    public static void register() {
        CHANNEL.registerMessage(ControlHandler.class, Control.class, 0, Side.SERVER);
        CHANNEL.registerMessage(StatusHandler.class, Status.class, 1, Side.CLIENT);
        CHANNEL.registerMessage(MotionHandler.class, Motion.class, 2, Side.CLIENT);
    }

    public static final class Control implements IMessage {
        private TemporalAction action;

        public Control() {}

        public Control(TemporalAction action) {
            this.action = action;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            if (buf.readableBytes() == 1) {
                int value = buf.readUnsignedByte();
                if (value < ACTIONS.length) {
                    action = ACTIONS[value];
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
                if (state != null && state.server().getPlayerList().getPlayerByUUID(player.getUniqueID()) == player) {
                    state.request(player, message.action);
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
        public int playbackSpeed = 100;

        public Status() {}

        public Status(TemporalMode mode, UUID owner, boolean immune, int speed, int playbackSpeed) {
            this.mode = mode;
            this.owner = owner;
            this.immune = immune;
            this.speed = speed;
            this.playbackSpeed = playbackSpeed;
        }

        @Override
        public void fromBytes(ByteBuf buf) {
            int id = buf.readUnsignedByte();
            mode = id < MODES.length ? MODES[id] : TemporalMode.NORMAL;
            if (buf.readBoolean()) {
                owner = new UUID(buf.readLong(), buf.readLong());
            }
            immune = buf.readBoolean();
            speed = Math.max(5, Math.min(100, buf.readUnsignedByte()));
            playbackSpeed = Math.max(25, Math.min(100, buf.readUnsignedByte()));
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
            buf.writeByte(playbackSpeed);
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

    public record Pose(int entityId, double x, double y, double z, float yaw, float pitch) {
        public Pose(Entity entity) {
            this(entity.getEntityId(), entity.posX, entity.posY, entity.posZ, entity.rotationYaw, entity.rotationPitch);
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
            if (count > POSE_LIMIT || buf.readableBytes() != count * POSE_BYTES) {
                return;
            }
            List<Pose> decoded = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                decoded.add(new Pose(buf.readInt(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readFloat()));
            }
            poses = decoded;
        }

        @Override
        public void toBytes(ByteBuf buf) {
            buf.writeInt(dimension);
            buf.writeShort(poses.size());
            for (Pose pose : poses) {
                buf.writeInt(pose.entityId());
                buf.writeDouble(pose.x());
                buf.writeDouble(pose.y());
                buf.writeDouble(pose.z());
                buf.writeFloat(pose.yaw());
                buf.writeFloat(pose.pitch());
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
