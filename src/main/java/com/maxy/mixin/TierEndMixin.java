package com.maxy.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.section.SectionRuntime;
import com.maxy.world.MaxYWorldTypes;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.SpikeFeature;
import net.minecraft.world.phys.Vec3;

/**
 * Tiered world types: the End's fixed heights (pillars, gateways, fallback islands) move into the
 * End tier ({@code endShift} above vanilla's), and the dragon fight runs on the tiered level with
 * its origin at the End tier.
 */
public final class TierEndMixin {
    private TierEndMixin() {
    }

    /** Pillars: heights, their bottom (vanilla's End bottom 0) and the air they clear above 65, all in the End tier. */
    @Mixin(SpikeFeature.class)
    public abstract static class Spikes {
        @WrapMethod(method = "getSpikesForLevel")
        private static List<SpikeFeature.EndSpike> maxy$inTier(WorldGenLevel level, Operation<List<SpikeFeature.EndSpike>> original) {
            List<SpikeFeature.EndSpike> spikes = original.call(level);
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            if (tiers == null) {
                return spikes;
            }
            return spikes.stream()
                    .map(spike -> new SpikeFeature.EndSpike(spike.getCenterX(), spike.getCenterZ(), spike.getRadius(),
                            spike.getHeight() + tiers.endShift(), spike.isGuarded()))
                    .toList();
        }

        @WrapOperation(method = "placeSpike", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/ServerLevelAccessor;getMinBuildHeight()I"))
        private int maxy$bottom(ServerLevelAccessor level, Operation<Integer> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            return tiers == null ? original.call(level) : tiers.endShift();
        }

        @ModifyConstant(method = "placeSpike", constant = @Constant(intValue = 65))
        private int maxy$clearAbove(int y, @Local(argsOnly = true) ServerLevelAccessor level) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            return tiers == null ? y : y + tiers.endShift();
        }
    }

    /** The fight on a tiered level: created with its origin at the End tier. */
    @Mixin(ServerLevel.class)
    public abstract static class Fight {
        @Inject(method = "<init>", at = @At("TAIL"))
        private void maxy$tierFight(CallbackInfo ci) {
            ServerLevel level = (ServerLevel) (Object) this;
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            if (tiers != null && level.getDragonFight() == null) {
                level.setDragonFight(new EndDragonFight(level, level.getSeed(),
                        level.getServer().getWorldData().endDragonFightData(), new BlockPos(0, tiers.endShift(), 0)));
            }
        }
    }

    /** Gateways appear at vanilla's height 75 in the fight's frame. */
    @Mixin(EndDragonFight.class)
    public abstract static class Gateways {
        @Shadow
        @Final
        private BlockPos origin;

        @ModifyConstant(method = "spawnNewGateway()V", constant = @Constant(intValue = 75))
        private int maxy$gatewayHeight(int y) {
            return y + this.origin.getY();
        }
    }

    /**
     * Gateway exits: the tier's End counts as the End; a chunk is empty unless the End tier holds
     * blocks there (the overworld below always does); the search generates the End tier it reads.
     */
    @Mixin(TheEndGatewayBlockEntity.class)
    public abstract static class GatewayExit {
        @WrapOperation(method = "getPortalPosition", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/server/level/ServerLevel;dimension()Lnet/minecraft/resources/ResourceKey;"))
        private net.minecraft.resources.ResourceKey<Level> maxy$tierEnd(ServerLevel level,
                Operation<net.minecraft.resources.ResourceKey<Level>> original, @Local(argsOnly = true) BlockPos pos) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            return tiers != null && tiers.tierAt(pos.getY()) == MaxYWorldTypes.Tier.END ? Level.END : original.call(level);
        }

        @WrapMethod(method = "findOrCreateValidTeleportPos")
        private static BlockPos maxy$generateEndTier(ServerLevel level, BlockPos pos, Operation<BlockPos> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            if (tiers == null) {
                return original.call(level, pos);
            }
            return SectionRuntime.generatingReads(tiers.endBottom(), tiers.endTop() - 1, () -> original.call(level, pos));
        }

        @WrapMethod(method = "isChunkEmpty")
        private static boolean maxy$emptyEndTier(ServerLevel level, Vec3 pos, Operation<Boolean> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            if (tiers == null) {
                return original.call(level, pos);
            }
            LevelChunk chunk = level.getChunk(Mth.floor(pos.x / 16.0), Mth.floor(pos.z / 16.0));
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) >= tiers.endBottom()) {
                        return false;
                    }
                }
            }
            return true;
        }

        @WrapOperation(method = "findValidSpawnInChunk", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/chunk/LevelChunk;getHighestSectionPosition()I"))
        private static int maxy$scanFromEndTop(LevelChunk chunk, Operation<Integer> original) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(chunk.getLevel());
            int highest = original.call(chunk);
            return tiers == null ? highest : Math.max(highest, tiers.endTop() - 16);
        }

        @ModifyConstant(method = "findOrCreateValidTeleportPos", constant = @Constant(doubleValue = 75.0))
        private static double maxy$islandHeight(double y, @Local(argsOnly = true) ServerLevel level) {
            MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiersOf(level);
            return tiers == null ? y : y + tiers.endShift();
        }
    }
}
