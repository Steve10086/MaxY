package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.generation.SectionDecorationContext;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Section-covered snow and ice. Vanilla's feature takes each block column's height from the
 * MOTION_BLOCKING heightmap and runs once per chunk from the level bottom; in a section pass that
 * heightmap is the NOISE-stage one (it ignores carvers) and the bottom section cannot read the
 * surface. Here every section runs it (PlacedFeatureMixin) and handles only the block columns whose
 * surface lies in its own band, finding that surface from the blocks it reads: its own section as
 * decorated so far and its neighbours as generated, above that the column's NOISE profile. Snow,
 * ice and snowy grass then follow vanilla's rules at that surface.
 */
@Mixin(SnowAndFreezeFeature.class)
public abstract class SnowAndFreezeFeatureMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void maxy$sectionCoveredSnow(
            FeaturePlaceContext<NoneFeatureConfiguration> context, CallbackInfoReturnable<Boolean> cir) {
        SectionDecorationContext section = SectionDecorationContext.current();
        if (section == null) {
            return;
        }
        WorldGenLevel level = context.level();
        BlockPos origin = context.origin();
        BlockPos.MutableBlockPos surface = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                int x = origin.getX() + i;
                int z = origin.getZ() + j;
                int height = surfaceInBand(level, x, z, section.bandMinY());
                if (!section.inBand(height)) {
                    continue;
                }
                surface.set(x, height, z);
                below.set(surface).move(Direction.DOWN, 1);
                Biome biome = level.getBiome(surface).value();
                if (biome.shouldFreeze(level, below, false)) {
                    level.setBlock(below, Blocks.ICE.defaultBlockState(), 2);
                }
                if (biome.shouldSnow(level, surface)) {
                    level.setBlock(surface, Blocks.SNOW.defaultBlockState(), 2);
                    BlockState ground = level.getBlockState(below);
                    if (ground.hasProperty(SnowyDirtBlock.SNOWY)) {
                        level.setBlock(below, ground.setValue(SnowyDirtBlock.SNOWY, true), 2);
                    }
                }
            }
        }
        cir.setReturnValue(true);
    }

    /**
     * The MOTION_BLOCKING height of block column (x, z) if it lies in the band starting at
     * {@code bandMinY}, else {@code Integer.MIN_VALUE}. Scans down from above the band's upper
     * neighbour (or the NOISE-stage surface, if higher) to the block under the band.
     */
    private static int surfaceInBand(WorldGenLevel level, int x, int z, int bandMinY) {
        // The NOISE-stage height (with this pass's own writes) is never below the real surface:
        // carvers only remove blocks. A column whose height is under the band has no surface in it,
        // without reading a block (air sections above the terrain read none).
        int height = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        if (height < bandMinY) {
            return Integer.MIN_VALUE;
        }
        int start = Math.min(level.getMaxBuildHeight() - 1, Math.max(height - 1, bandMinY + 31));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, start, z);
        for (int y = start; y >= bandMinY - 1 && y >= level.getMinBuildHeight(); y--) {
            if (Heightmap.Types.MOTION_BLOCKING.isOpaque().test(level.getBlockState(pos.setY(y)))) {
                return y + 1;
            }
        }
        return Integer.MIN_VALUE;
    }
}
