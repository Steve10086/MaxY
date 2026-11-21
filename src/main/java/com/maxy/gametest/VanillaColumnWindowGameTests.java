package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;
import com.maxy.section.SectionStatus;
import com.maxy.section.generation.ColumnMetadata;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationSession;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaColumnWindowGameTests {
    private VanillaColumnWindowGameTests() {
    }

    /**
     * MaxY's window for vanilla's overworld-family generators against full evaluation: every
     * section's NOISE + SURFACE blocks must be identical; heightmap differences (a column whose
     * top block lies below the window) are counted and logged. Own batch: the window registration
     * is switched off and on while it runs.
     */
    @GameTest(template = "empty", timeoutTicks = 2400, batch = "maxyVanillaColumnWindow")
    public static void vanillaWindowMatchesFullEvaluation(GameTestHelper helper) {
        StringBuilder report = new StringBuilder();
        String failure = null;
        for (ResourceKey<NoiseGeneratorSettings> key : new ResourceKey[] {NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.LARGE_BIOMES, NoiseGeneratorSettings.AMPLIFIED}) {
            String result = compare(helper.getLevel(), key, key == NoiseGeneratorSettings.OVERWORLD ? 6 : 3, report);
            if (result != null && failure == null) {
                failure = result;
            }
        }
        report.append(timing(helper.getLevel()));
        MaxYMod.LOGGER.info("Vanilla column window validation:{}", report);
        helper.assertTrue(failure == null, failure);
        helper.succeed();
    }

    /**
     * The window applies only to settings equal to vanilla's built-in ones: the loaded overworld
     * family matches, the same settings with another surface rule (a mod changing the entry in
     * place) do not.
     */
    @GameTest(template = "empty")
    public static void vanillaWindowRequiresUnchangedSettings(GameTestHelper helper) {
        var registry = helper.getLevel().registryAccess().registryOrThrow(Registries.NOISE_SETTINGS);
        for (ResourceKey<NoiseGeneratorSettings> key : new ResourceKey[] {NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.LARGE_BIOMES, NoiseGeneratorSettings.AMPLIFIED}) {
            helper.assertTrue(com.maxy.section.generation.VanillaColumnWindows.matchesVanilla(key, registry.getOrThrow(key)),
                    key.location() + " should match vanilla");
        }
        NoiseGeneratorSettings overworld = registry.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseGeneratorSettings changed = new NoiseGeneratorSettings(overworld.noiseSettings(), overworld.defaultBlock(),
                overworld.defaultFluid(), overworld.noiseRouter(),
                net.minecraft.world.level.levelgen.SurfaceRules.state(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
                overworld.spawnTarget(), overworld.seaLevel(), overworld.disableMobGeneration(), overworld.aquifersEnabled(),
                overworld.oreVeinsEnabled(), overworld.useLegacyRandomSource());
        helper.assertFalse(com.maxy.section.generation.VanillaColumnWindows.matchesVanilla(NoiseGeneratorSettings.OVERWORLD, changed),
                "changed surface rule should not match vanilla");
        helper.succeed();
    }

    private static String compare(ServerLevel level, ResourceKey<NoiseGeneratorSettings> key, int grid, StringBuilder report) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(key);
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(
                MultiNoiseBiomeSource.createFromPreset(registries
                        .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)),
                settings);
        ColumnNoiseWindow window = MaxYApi.columnNoiseWindow(generator);
        if (window == null) {
            return key.location() + " has no vanilla column window registered";
        }
        RandomState windowedState = randomState(level, settings);
        RandomState fullState = randomState(level, settings);
        int columns = 0;
        int heightmapValues = 0;
        int heightmapMismatches = 0;
        int columnsWithMismatch = 0;
        int sections = 0;
        long windowBlocks = 0;
        long windowedNanos = 0;
        long fullNanos = 0;
        int noiseHeight = settings.value().noiseSettings().height();
        for (int i = 0; i < grid; i++) {
            for (int j = 0; j < grid; j++) {
                ChunkPos pos = new ChunkPos(1600 + i * 37, 1600 + j * 53);
                columns++;
                ColumnNoiseWindow.Range range = window.range(pos, windowedState);
                windowBlocks += Math.min(range.maxY(), level.getMaxBuildHeight() - 1) - Math.max(range.minY(), level.getMinBuildHeight()) + 1;
                long start = System.nanoTime();
                ColumnMetadata windowed = ColumnMetadata.generate(level, pos, generator, windowedState, level.structureManager());
                windowedNanos += System.nanoTime() - start;
                MaxYApi.registerColumnNoiseWindow(key, null);
                ColumnMetadata full;
                try {
                    start = System.nanoTime();
                    full = ColumnMetadata.generate(level, pos, generator, fullState, level.structureManager());
                    fullNanos += System.nanoTime() - start;
                } finally {
                    MaxYApi.registerColumnNoiseWindow(key, window);
                }
                boolean mismatch = false;
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    for (int k = 0; k < ColumnMetadata.SURFACE_VALUE_COUNT; k++) {
                        heightmapValues++;
                        if (windowed.height(type, k & 15, k >> 4) != full.height(type, k & 15, k >> 4)) {
                            heightmapMismatches++;
                            mismatch = true;
                        }
                    }
                }
                if (mismatch) {
                    columnsWithMismatch++;
                }
                for (int sectionY = level.getMinSection(); sectionY < level.getMaxSection(); sectionY++) {
                    LevelChunkSection a = surfaced(level, generator, windowedState, pos, sectionY, true, key);
                    LevelChunkSection b = surfaced(level, generator, fullState, pos, sectionY, false, key);
                    if (a == null) {
                        continue;
                    }
                    sections++;
                    for (int k = 0; k < 4096; k++) {
                        int x = k & 15;
                        int y = (k >> 8) & 15;
                        int z = (k >> 4) & 15;
                        if (a.getBlockState(x, y, z) != b.getBlockState(x, y, z)) {
                            return key.location() + " " + pos + " section " + sectionY + " local " + x + "," + y + "," + z
                                    + ": windowed " + a.getBlockState(x, y, z) + " vs full " + b.getBlockState(x, y, z)
                                    + " (window " + range + ")";
                        }
                    }
                }
            }
        }
        report.append(String.format(" %s: %d columns, mean window %.0f of %d blocks, %d sections identical,"
                        + " heightmap values differing %d of %d (in %d columns), column evaluation %.1f ms windowed vs %.1f ms full",
                key.location(), columns, (double) windowBlocks / columns, noiseHeight, sections,
                heightmapMismatches, heightmapValues, columnsWithMismatch,
                windowedNanos / 1e6 / columns, fullNanos / 1e6 / columns));
        return null;
    }

    /** Column evaluation time over a contiguous 8x8 block (neighbour windows are shared, as in a world). */
    private static String timing(ServerLevel level) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(
                MultiNoiseBiomeSource.createFromPreset(registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)), settings);
        ColumnNoiseWindow window = MaxYApi.columnNoiseWindow(generator);
        long[] nanos = new long[2];
        String[] sampler = new String[2];
        long windowNanos = 0;
        int windows = 0;
        for (int pass = 0; pass < 2; pass++) {
            RandomState state = randomState(level, settings);
            if (pass == 0) {
                // Windows of the block and of the neighbours aquifers reach, computed up front.
                long start = System.nanoTime();
                for (int x = 2997; x <= 3009; x++) {
                    for (int z = 2997; z <= 3009; z++) {
                        window.range(new ChunkPos(x, z), state);
                        windows++;
                    }
                }
                windowNanos = System.nanoTime() - start;
            } else {
                MaxYApi.registerColumnNoiseWindow(NoiseGeneratorSettings.OVERWORLD, null);
            }
            try {
                com.maxy.section.generation.GenerationTimings.reset();
                for (int i = 0; i < 64; i++) {
                    ChunkPos pos = new ChunkPos(3000 + (i & 7), 3000 + (i >> 3));
                    long start = System.nanoTime();
                    ColumnMetadata.generate(level, pos, generator, state, level.structureManager());
                    nanos[pass] += System.nanoTime() - start;
                }
                sampler[pass] = com.maxy.section.generation.GenerationTimings.report(1).stream()
                        .filter(line -> line.contains("COLUMN_METADATA")).findFirst().orElse("?").trim();
            } finally {
                MaxYApi.registerColumnNoiseWindow(NoiseGeneratorSettings.OVERWORLD, window);
            }
        }
        return String.format(" contiguous 8x8 overworld: %.1f ms windowed vs %.1f ms full per column; window %.2f ms each;"
                        + " sampler windowed [%s] full [%s]",
                nanos[0] / 64e6, nanos[1] / 64e6, windowNanos / 1e6 / windows, sampler[0], sampler[1]);
    }

    /** NOISE + SURFACE of one section, with the window registered or not. */
    private static LevelChunkSection surfaced(ServerLevel level, NoiseBasedChunkGenerator generator, RandomState randomState,
            ChunkPos pos, int sectionY, boolean windowed, ResourceKey<NoiseGeneratorSettings> key) {
        ColumnNoiseWindow window = MaxYApi.columnNoiseWindow(generator);
        if (!windowed) {
            MaxYApi.registerColumnNoiseWindow(key, null);
        }
        try {
            ProtoChunk column = new ProtoChunk(pos, UpgradeData.EMPTY,
                    LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()),
                    level.registryAccess().registryOrThrow(Registries.BIOME), null);
            VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                    pos, column.getMinSection(), column.getMaxSection(), sectionY);
            VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                    level, column, sectionY, generator, randomState, finalState);
            if (!session.hasNoiseCoverage()) {
                return null;
            }
            new VanillaSectionGenerationPipeline().generate(session, SectionStatus.EMPTY, SectionStatus.SURFACE);
            return session.targetSection();
        } finally {
            MaxYApi.registerColumnNoiseWindow(key, window);
        }
    }

    private static RandomState randomState(ServerLevel level, Holder<NoiseGeneratorSettings> settings) {
        return RandomState.create(settings.value(), level.registryAccess().lookupOrThrow(Registries.NOISE), level.getSeed());
    }
}
