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

        int typeCount = HEIGHTMAP_TYPES.length;
        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        int[][] heightArrays = new int[typeCount][];
        @SuppressWarnings("unchecked")
        java.util.function.Predicate<BlockState>[] opaquePredicates = new java.util.function.Predicate[typeCount];
        for (int t = 0; t < typeCount; t++) {
            Heightmap.Types type = HEIGHTMAP_TYPES[t];
            int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
            java.util.Arrays.fill(values, level.getMinBuildHeight());
            heights.put(type, values);
            heightArrays[t] = values;
            opaquePredicates[t] = type.isOpaque();
        }

        // Height bands (stacked terrains): heightmaps of the blocks below each band top.
        int[] bandTops = com.maxy.world.MaxYWorldTypes.heightBands(settings);
        Map<Integer, Map<Heightmap.Types, int[]>> bandHeights = new java.util.HashMap<>();
        int[][][] bandArrays = bandTops.length == 0 ? null : new int[bandTops.length][typeCount][];
        for (int b = 0; b < bandTops.length; b++) {
            int top = bandTops[b];
            Map<Heightmap.Types, int[]> band = new EnumMap<>(Heightmap.Types.class);
            for (int t = 0; t < typeCount; t++) {
                int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
                java.util.Arrays.fill(values, level.getMinBuildHeight());
                band.put(HEIGHTMAP_TYPES[t], values);
                bandArrays[b][t] = values;
            }
            bandHeights.put(top, band);
        }

        // Top-down scan seals each heightmap type on its first opaque hit per (localX, localZ)
        // column, skipping all 6 predicate tests for the remaining underground blocks.
        int allTypesMask = (1 << typeCount) - 1;
        byte[] openHeightmaps = new byte[ColumnMetadata.SURFACE_VALUE_COUNT];
        java.util.Arrays.fill(openHeightmaps, (byte) allTypesMask);
        boolean hasBands = bandTops.length > 0;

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
                                if (!hasBands) {
                                    int openMask = openHeightmaps[index] & 0xFF;
                                    if (openMask != 0) {
                                        int rem = openMask;
                                        while (rem != 0) {
                                            int t = Integer.numberOfTrailingZeros(rem);
                                            rem &= rem - 1;
                                            if (opaquePredicates[t].test(state)) {
                                                heightArrays[t][index] = blockY + 1;
                                                openMask &= ~(1 << t);
                                            }
                                        }
                                        openHeightmaps[index] = (byte) openMask;
                                    }
                                } else {
                                    int topY = blockY + 1;
                                    for (int t = 0; t < typeCount; t++) {
                                        if (opaquePredicates[t].test(state)) {
                                            int[] values = heightArrays[t];
                                            if (topY > values[index]) {
                                                values[index] = topY;
                                            }
                                            for (int b = 0; b < bandTops.length; b++) {
                                                int[] band = bandArrays[b][t];
                                                if (blockY < bandTops[b] && topY > band[index]) {
                                                    band[index] = topY;
                                                }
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
        if (state == defaultBlock) {
            return ColumnNoiseProfile.DEFAULT_SOLID;
        }
        if (state.isAir()) {
            return ColumnNoiseProfile.AIR;
        }
        if (!state.getFluidState().isEmpty()) {
            return state.getFluidState().is(FluidTags.LAVA)
                    ? ColumnNoiseProfile.LAVA
                    : ColumnNoiseProfile.WATER;
        }
        return ColumnNoiseProfile.OTHER_SOLID;
    }

    static Aquifer.FluidPicker fluidPicker(NoiseGeneratorSettings settings) {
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
