package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.world.TierRules;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.raid.Raids;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.WetSpongeBlock;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;

/**
 * Tiered world types: vanilla's dimension-rule checks see the tier's dimension type at the
 * position they are about (TierRules). Each hook replaces one {@code dimensionType()} read.
 */
public final class TierRulesMixin {
    private static final String LEVEL_TYPE = "Lnet/minecraft/world/level/Level;dimensionType()Lnet/minecraft/world/level/dimension/DimensionType;";

    private TierRulesMixin() {
    }

    /** Water poured from a bucket evaporates in the Nether tier. */
    @Mixin(BucketItem.class)
    public abstract static class Bucket {
        @WrapOperation(method = "emptyContents(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/item/ItemStack;)Z",
                at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Broken or melted ice leaves no water in the Nether tier. */
    @Mixin(IceBlock.class)
    public abstract static class Ice {
        @WrapOperation(method = {"playerDestroy", "melt"}, at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Wet sponges dry in the Nether tier. */
    @Mixin(WetSpongeBlock.class)
    public abstract static class Sponge {
        @WrapOperation(method = "onPlace", at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Portals spawn zombified piglins only where the dimension is natural (not the Nether tier). */
    @Mixin(NetherPortalBlock.class)
    public abstract static class PortalSpawns {
        @WrapOperation(method = "randomTick", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/server/level/ServerLevel;dimensionType()Lnet/minecraft/world/level/dimension/DimensionType;"))
        private DimensionType maxy$tier(ServerLevel level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Piglins and hoglins are safe from zombification in the Nether tier only. */
    @Mixin({AbstractPiglin.class, Hoglin.class})
    public abstract static class Zombification {
        @WrapOperation(method = "isConverting", at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original) {
            return TierRules.at(level, ((Entity) (Object) this).blockPosition());
        }
    }

    /** No raids outside the Overworld tier. */
    @Mixin(Raids.class)
    public abstract static class Raid {
        @WrapOperation(method = "createOrExtendRaid", at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Beds explode in the Nether and End tiers; respawn anchors work in the Nether tier only. */
    @Mixin(BedBlock.class)
    public abstract static class Bed {
        @WrapOperation(method = "useWithoutItem", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/BedBlock;canSetSpawn(Lnet/minecraft/world/level/Level;)Z"))
        private boolean maxy$tier(Level level, Operation<Boolean> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos).bedWorks();
        }
    }

    @Mixin(RespawnAnchorBlock.class)
    public abstract static class Anchor {
        @WrapOperation(method = "useWithoutItem", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/RespawnAnchorBlock;canSetSpawn(Lnet/minecraft/world/level/Level;)Z"))
        private boolean maxy$tier(Level level, Operation<Boolean> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos).respawnAnchorWorks();
        }
    }

    @Mixin(net.minecraft.server.level.ServerPlayer.class)
    public abstract static class Respawn {
        @WrapOperation(method = "findRespawnAndUseSpawnBlock", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/BedBlock;canSetSpawn(Lnet/minecraft/world/level/Level;)Z"))
        private static boolean maxy$bed(Level level, Operation<Boolean> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos).bedWorks();
        }

        @WrapOperation(method = "findRespawnAndUseSpawnBlock", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/block/RespawnAnchorBlock;canSetSpawn(Lnet/minecraft/world/level/Level;)Z"))
        private static boolean maxy$anchor(Level level, Operation<Boolean> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos).respawnAnchorWorks();
        }

        /** Sleeping is only possible where the dimension is natural. */
        @WrapOperation(method = "lambda$startSleepInBed$13", at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$sleep(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }

    /** Lava flows faster and farther in the Nether tier: its tick, spread and scheduling see the tier. */
    @Mixin(LavaFluid.class)
    public abstract static class Lava {
        @WrapOperation(method = {"getSlopeFindDistance", "getDropOff", "getTickDelay"}, at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/LevelReader;dimensionType()Lnet/minecraft/world/level/dimension/DimensionType;"))
        private DimensionType maxy$tier(LevelReader level, Operation<DimensionType> original) {
            return TierRules.atFluid(level);
        }
    }

    @Mixin(FlowingFluid.class)
    public abstract static class FluidTick {
        @WrapMethod(method = "tick")
        private void maxy$fluidPos(Level level, BlockPos pos, FluidState state, Operation<Void> original) {
            TierRules.withFluidPos(pos, () -> original.call(level, pos, state));
        }
    }

    @Mixin(LiquidBlock.class)
    public abstract static class FluidSchedule {
        @WrapOperation(method = {"onPlace", "neighborChanged"}, at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/material/FlowingFluid;getTickDelay(Lnet/minecraft/world/level/LevelReader;)I"))
        private int maxy$fluidPos(FlowingFluid fluid, LevelReader level, Operation<Integer> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.withFluidPos(pos, () -> original.call(fluid, level));
        }

        @WrapOperation(method = "updateShape", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/material/FlowingFluid;getTickDelay(Lnet/minecraft/world/level/LevelReader;)I"))
        private int maxy$shapePos(FlowingFluid fluid, LevelReader level, Operation<Integer> original,
                @Local(argsOnly = true, ordinal = 0) BlockPos pos) {
            return TierRules.withFluidPos(pos, () -> original.call(fluid, level));
        }
    }

    /** NeoForge's fluid vaporization (water placed in the Nether tier). */
    @Mixin(value = net.neoforged.neoforge.fluids.FluidType.class, remap = false)
    public abstract static class Vaporize {
        @WrapOperation(method = "isVaporizedOnPlacement", at = @At(value = "INVOKE", target = LEVEL_TYPE))
        private DimensionType maxy$tier(Level level, Operation<DimensionType> original, @Local(argsOnly = true) BlockPos pos) {
            return TierRules.at(level, pos);
        }
    }
}
