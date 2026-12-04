package timewalk.world;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import timewalk.TimeWalk;
import timewalk.engine.TemporalMode;

import java.util.Collections;
import java.util.List;

public final class TemporalCommand extends CommandBase {
    @Override
    public String getName() {
        return "timewalk";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "commands.timewalk.usage";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        TemporalServer state = TimeWalk.state(server);
        if (state == null || args.length != 1) {
            throw new WrongUsageException(getUsage(sender));
        }
        if ("resume".equals(args[0]) && sender.canUseCommand(2, getName())) {
            state.resume();
            return;
        }
        EntityPlayerMP player = getCommandSenderAsPlayer(sender);
        TemporalMode target = switch (args[0]) {
            case "stop" -> TemporalMode.STOPPED;
            case "slow" -> TemporalMode.SLOWED;
            case "fast" -> TemporalMode.ACCELERATED;
            case "resume" -> TemporalMode.NORMAL;
            default -> throw new WrongUsageException(getUsage(sender));
        };
        state.request(player, target);
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos pos) {
        return args.length == 1 ? getListOfStringsMatchingLastWord(args, "stop", "slow", "fast", "resume") : Collections.emptyList();
    }
}
