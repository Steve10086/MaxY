package com.maxy.mixin;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;
import com.maxy.world.MaxYWorldTypes;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.levelgen.feature.EndPlatformFeature;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;

/**
 * Tiered world types: nether and end portals lead to another tier of the same level instead of
 * another dimension. Nether portals keep vanilla's 1:8 horizontal scale and map Y proportionally
 * between the overworld and nether tiers; end portals lead to the End tier's spawn platform and
 * back to the respawn point.
 */
public final class TierPortalMixin {
    private TierPortalMixin() {
    }

    @Mixin(NetherPortalBlock.class)
    public abstract static class Nether {
        @Shadow
        @Nullable
        private DimensionTransition getExitPortal(ServerLevel level, Entity entity, BlockPos pos, BlockPos exitPos,
                boolean isNether, WorldBorder worldBorder) {
            throw new AssertionError();
        }

        @WrapMethod(method = "getPortalDestination")
        private DimensionTransition maxy$sameLevelTier(ServerLevel level, Entity entity, BlockPos pos, Operation<DimensionTransition> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(level);
            if (tiers == null) {
                return original.call(level, entity, pos);
            }
            boolean toNether = tiers.tierAt(pos.getY()) != MaxYWorldTypes.Tier.NETHER;
            double scale = toNether ? 1.0 / 8.0 : 8.0;
            int y = toNether ? tiers.overworldToNether(entity.getBlockY()) : tiers.netherToOverworld(entity.getBlockY());
            WorldBorder border = level.getWorldBorder();
            BlockPos exit = border.clampToBounds(entity.getX() * scale, y, entity.getZ() * scale);
            return this.getExitPortal(level, entity, pos, exit, toNether, border);
        }
    }

    @Mixin(EndPortalBlock.class)
    public abstract static class End {
        @WrapMethod(method = "getPortalDestination")
        private DimensionTransition maxy$sameLevelTier(ServerLevel level, Entity entity, BlockPos pos, Operation<DimensionTransition> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(level);
            if (tiers == null) {
                return original.call(level, entity, pos);
            }
            if (tiers.tierAt(pos.getY()) == MaxYWorldTypes.Tier.END) {
                if (entity instanceof ServerPlayer player) {
                    return player.findRespawnPositionAndUseSpawnBlock(false, DimensionTransition.DO_NOTHING);
                }
                Vec3 spawn = entity.adjustSpawnLocation(level, level.getSharedSpawnPos()).getBottomCenter();
                return new DimensionTransition(level, spawn, entity.getDeltaMovement(), entity.getYRot(), entity.getXRot(),
                        DimensionTransition.PLAY_PORTAL_SOUND.then(DimensionTransition.PLACE_PORTAL_TICKET));
            }
            BlockPos spawn = ServerLevel.END_SPAWN_POINT.above(tiers.endShift());
            Vec3 arrival = spawn.getBottomCenter();
            BlockPos platform = BlockPos.containing(arrival).below();
            SectionRuntime.generatingReads(platform.getY() - 16, platform.getY() + 16, () -> {
                EndPlatformFeature.createEndPlatform(level, platform, true);
                return null;
            });
            if (entity instanceof ServerPlayer) {
                arrival = arrival.subtract(0.0, 1.0, 0.0);
            }
            return new DimensionTransition(level, arrival, entity.getDeltaMovement(), Direction.WEST.toYRot(), entity.getXRot(),
                    DimensionTransition.PLAY_PORTAL_SOUND.then(DimensionTransition.PLACE_PORTAL_TICKET));
        }
    }
}
