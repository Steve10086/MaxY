package com.maxy.section.generation;

import java.util.EnumMap;
import java.util.Map;

import com.maxy.mixin.NoiseChunkAccessor;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Samples all column heightmaps and the raw {@code NOISE}-stage column profile from one shared
 * noise chunk.
 *
 * <p>This mirrors the block-scan loop in vanilla {@code NoiseBasedChunkGenerator.doFill}, but
 * updates only the six 16x16 heightmap grids; it does not allocate sections or write blocks. It
 * replaces the former per-heightmap/per-block-column {@code getBaseHeight} calls, which created a
 * full-height NoiseChunk for every (x,z,type) tuple.</p>
 */
final class ColumnHeightmapSampler {
    private static final Heightmap.Types[] HEIGHTMAP_TYPES = Heightmap.Types.values();

    private ColumnHeightmapSampler() {
    }

    /** {@code blocks} is null when not requested. */
    record Result(Map<Heightmap.Types, int[]> heights, ColumnNoiseProfile noiseProfile, @javax.annotation.Nullable ColumnNoiseBlocks blocks,
            Map<Integer, Map<Heightmap.Types, int[]>> bandHeights) {
    }

    /**
     * {@code structureManager} feeds the Beardifier. Off the server thread it must be region
     * scoped ({@code StructureManager.forWorldGenRegion}), as in vanilla's {@code doFill}: the
     * level's own manager loads chunks through the server thread.
     */
    static Result sample(
            ServerLevel level,
            ChunkPos columnPos,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            net.minecraft.world.level.StructureManager structureManager,
            boolean recordBlocks) {
        long start = GenerationTimings.start();
        try {
            return sampleTimed(level, columnPos, generator, randomState, structureManager, recordBlocks);
        } finally {
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.COLUMN_METADATA, start);
        }
    }

    private static Result sampleTimed(
            ServerLevel level,
            ChunkPos columnPos,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            net.minecraft.world.level.StructureManager structureManager,
            boolean recordBlocks) {
        NoiseGeneratorSettings settings = generator.generatorSettings().value();
        LevelHeightAccessor heightAccessor =
                LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight());
        NoiseSettings fullRange = settings.noiseSettings().clampToHeightAccessor(heightAccessor);
        // With a ColumnNoiseWindow only the window is evaluated: above it the column reads as air,
        // below it the profile's bottom run continues to the noise range's bottom.
        NoiseSettings noiseSettings = ColumnNoiseWindows.forColumn(generator, fullRange, columnPos.x, columnPos.z, randomState);
        int evaluatedTop = noiseSettings.minY() + noiseSettings.height() - 1;
        int cellWidth = noiseSettings.getCellWidth();
        int cellHeight = noiseSettings.getCellHeight();
        if (cellWidth <= 0 || cellHeight <= 0 || 16 % cellWidth != 0) {
            throw new IllegalStateException("Invalid noise cell dimensions " + cellWidth + "x" + cellHeight);
        }

        int minCellY = Mth.floorDiv(noiseSettings.minY(), cellHeight);
        int cellCountY = Mth.floorDiv(noiseSettings.height(), cellHeight);
        int cellCountXZ = 16 / cellWidth;

        NoiseChunk noiseChunk = new NoiseChunk(
                cellCountXZ,
                randomState,
                columnPos.getMinBlockX(),
                columnPos.getMinBlockZ(),
                noiseSettings,
                Beardifier.forStructuresInChunk(structureManager, columnPos),
                settings,
                fluidPicker(settings),
                Blender.empty());
        // Same preliminary surface as every section NoiseChunk: per quart column, over that
        // column's window (neighbouring quart columns may lie in other chunk columns).
        PreliminarySurfaceLevels.install(noiseChunk, randomState, generator, heightAccessor);
        NoiseChunkAccessor accessor = (NoiseChunkAccessor) noiseChunk;

        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        for (Heightmap.Types type : HEIGHTMAP_TYPES) {
            int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
            java.util.Arrays.fill(values, level.getMinBuildHeight());
            heights.put(type, values);
        }

        // Height bands (stacked terrains): heightmaps of the blocks below each band top.
        int[] bandTops = com.maxy.world.MaxYWorldTypes.heightBands(settings);
        Map<Integer, Map<Heightmap.Types, int[]>> bandHeights = new java.util.HashMap<>();
        for (int top : bandTops) {
            Map<Heightmap.Types, int[]> band = new EnumMap<>(Heightmap.Types.class);
            for (Heightmap.Types type : HEIGHTMAP_TYPES) {
                int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
                java.util.Arrays.fill(values, level.getMinBuildHeight());
                band.put(type, values);
            }
            bandHeights.put(top, band);
        }

        BlockState defaultBlock = settings.defaultBlock();
        ColumnNoiseProfile.Builder profile = new ColumnNoiseProfile.Builder(fullRange.minY(), evaluatedTop);
        ColumnNoiseBlocks.Builder blocks = recordBlocks
                ? new ColumnNoiseBlocks.Builder(noiseSettings.minY(), evaluatedTop)
                : null;
        Aquifer aquifer = noiseChunk.aquifer();

        accessor.maxy$initializeForFirstCellX();

        for (int cellX = 0; cellX < cellCountXZ; cellX++) {
            accessor.maxy$advanceCellX(cellX);
            for (int cellZ = 0; cellZ < cellCountXZ; cellZ++) {
                for (int cellY = cellCountY - 1; cellY >= 0; cellY--) {
                    accessor.maxy$selectCellYZ(cellY, cellZ);
                    for (int innerY = cellHeight - 1; innerY >= 0; innerY--) {
                        int blockY = (minCellY + cellY) * cellHeight + innerY;
                        accessor.maxy$updateForY(blockY, (double) innerY / (double) cellHeight);

                        for (int innerX = 0; innerX < cellWidth; innerX++) {
                            int blockX = columnPos.getMinBlockX() + cellX * cellWidth + innerX;
                            int localX = blockX & 15;
                            accessor.maxy$updateForX(blockX, (double) innerX / (double) cellWidth);

                            for (int innerZ = 0; innerZ < cellWidth; innerZ++) {
                                int blockZ = columnPos.getMinBlockZ() + cellZ * cellWidth + innerZ;
                                int localZ = blockZ & 15;
                                accessor.maxy$updateForZ(blockZ, (double) innerZ / (double) cellWidth);

                                BlockState state = accessor.maxy$getInterpolatedState();
                                if (state == null) {
                                    state = defaultBlock;
                                }
                                profile.accept(localX, localZ, blockY, category(state, defaultBlock));
                                if (blocks != null) {
                                    blocks.accept(localX, localZ, blockY, state);
                                    // doFill's post-processing mark, read right after this block's substance.
                                    if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                                        blocks.markPostProcessing(localX, localZ, blockY);
                                    }
                                }
                                if (state.isAir()) {
                                    continue;
                                }

                                int index = localZ * ColumnMetadata.COLUMN_WIDTH + localX;
                                for (Heightmap.Types type : HEIGHTMAP_TYPES) {
                                    if (type.isOpaque().test(state)) {
                                        int[] values = heights.get(type);
                                        if (blockY + 1 > values[index]) {
                                            values[index] = blockY + 1;
                                        }
                                        for (int top : bandTops) {
                                            int[] band = bandHeights.get(top).get(type);
                                            if (blockY < top && blockY + 1 > band[index]) {
                                                band[index] = blockY + 1;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            accessor.maxy$swapSlices();
        }
        accessor.maxy$stopInterpolation();
        return new Result(heights, profile.build(), blocks == null ? null : blocks.build(), bandHeights);
    }

    static byte category(BlockState state, BlockState defaultBlock) {
        if (state.isAir()) {
            return ColumnNoiseProfile.AIR;
        }
        if (!state.getFluidState().isEmpty()) {
            return state.getFluidState().is(FluidTags.LAVA)
                    ? ColumnNoiseProfile.LAVA
                    : ColumnNoiseProfile.WATER;
        }
        return state == defaultBlock ? ColumnNoiseProfile.DEFAULT_SOLID : ColumnNoiseProfile.OTHER_SOLID;
    }

    private static Aquifer.FluidPicker fluidPicker(NoiseGeneratorSettings settings) {
        Aquifer.FluidPicker tiered = com.maxy.world.MaxYWorldTypes.fluidPicker(settings);
        if (tiered != null) {
            return tiered;
        }
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus fluid = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        int cutoff = Math.min(-54, settings.seaLevel());
        return (x, y, z) -> y < cutoff ? lava : fluid;
    }
}
