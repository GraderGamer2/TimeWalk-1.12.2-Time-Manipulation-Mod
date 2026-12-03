package timewalk.world;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.DamageSource;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;

import java.util.UUID;

public sealed interface DeferredUpdate {
    void apply(WorldServer world);

    record Neighbor(BlockPos position, Block block, BlockPos source, boolean observer) implements DeferredUpdate {
        public Neighbor {
            position = position.toImmutable();
            source = source.toImmutable();
        }

        @Override
        public void apply(WorldServer world) {
            if (!world.isBlockLoaded(position)) {
                return;
            }
            if (observer) {
                world.observedNeighborChanged(position, block, source);
            } else {
                world.neighborChanged(position, block, source);
            }
        }
    }

    record Attack(UUID target, DamageSource source, float amount) implements DeferredUpdate {
        @Override
        public void apply(WorldServer world) {
            Entity entity = world.getEntityFromUuid(target);
            if (entity instanceof EntityLivingBase living && living.isEntityAlive()) {
                living.attackEntityFrom(source, amount);
            }
        }
    }
}
