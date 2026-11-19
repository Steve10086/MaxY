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

    /** {@code blocks} is null when not requested or when a {@code ColumnNoiseProvider} supplied the data. */
    record Result(Map<Heightmap.Types, int[]> heights, ColumnNoiseProfile noiseProfile, @javax.annotation.Nullable ColumnNoiseBlocks blocks) {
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
        long start = System.nanoTime();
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
        NoiseSettings noiseSettings = settings.noiseSettings().clampToHeightAccessor(heightAccessor);
        com.maxy.api.ColumnNoiseProvider provider = com.maxy.api.MaxYApi.columnNoiseProvider(generator);
        if (provider != null) {
            return fromProvider(provider.sample(new com.maxy.api.ColumnNoiseProvider.Request(
                    level, columnPos, generator, randomState, structureManager, noiseSettings)), columnPos);
        }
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
        NoiseChunkAccessor accessor = (NoiseChunkAccessor) noiseChunk;

        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        for (Heightmap.Types type : HEIGHTMAP_TYPES) {
            int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
            java.util.Arrays.fill(values, level.getMinBuildHeight());
            heights.put(type, values);
        }

        BlockState defaultBlock = settings.defaultBlock();
        ColumnNoiseProfile.Builder profile = new ColumnNoiseProfile.Builder(noiseSettings.minY());
        ColumnNoiseBlocks.Builder blocks = recordBlocks ? new ColumnNoiseBlocks.Builder(noiseSettings.minY()) : null;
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
        return new Result(heights, profile.build(), blocks == null ? null : blocks.build());
    }

    /** A provider's data, checked against the declared shape: wrong data must not reach generation. */
    private static Result fromProvider(com.maxy.api.ColumnNoiseProvider.Data data, ChunkPos columnPos) {
        if (data == null || data.heights() == null || data.profile() == null) {
            throw new IllegalStateException("ColumnNoiseProvider returned no data for column " + columnPos);
        }
        Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
        for (Heightmap.Types type : HEIGHTMAP_TYPES) {
            int[] values = data.heights().get(type);
            if (values == null || values.length != ColumnMetadata.SURFACE_VALUE_COUNT) {
                throw new IllegalStateException(
                        "ColumnNoiseProvider heightmap " + type + " for column " + columnPos + " must have "
                                + ColumnMetadata.SURFACE_VALUE_COUNT + " values");
            }
            heights.put(type, values.clone());
        }
        return new Result(heights, data.profile(), null);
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
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus fluid = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        int cutoff = Math.min(-54, settings.seaLevel());
        return (x, y, z) -> y < cutoff ? lava : fluid;
    }
}
