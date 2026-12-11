package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.FarSections;
import com.maxy.api.MaxYApi;
import com.maxy.network.ReceivedSections;
import com.maxy.network.SectionNetwork;
import com.maxy.section.FarRingSections;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.ColumnMetadata;
import com.maxy.section.generation.ColumnNoiseProfile;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class MaxYApiGameTests {
    private MaxYApiGameTests() {
    }

    /**
     * A column declares the surface layer and the air above it, as the generator's FarSections changes
     * them. Own batch: it is registered for the overworld settings while the test runs.
     */
    @GameTest(template = "empty", batch = "maxyApiFarSections")
    public static void farSectionsExtendTheSurfaceLayer(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(
                MultiNoiseBiomeSource.createFromPreset(registries
                        .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)),
                settings);
        RandomState randomState = RandomState.create(
                settings.value(), registries.lookupOrThrow(Registries.NOISE), level.getSeed());
        ChunkPos column = new ChunkPos(3, -7);

        FarSections previous = MaxYApi.registerFarSections(NoiseGeneratorSettings.OVERWORLD,
                (pos, state, surface, air) -> {
                    if (pos.equals(column) && surface.contains(4) && air.contains(6)) {
                        surface.add(-2);
                        air.add(-1);
                        air.remove(7);
                    }
                });
        try {
            // Surface blocks from y 64 to y 95: sections 4 and 5, air from 6 up.
            FarRingSections.Column result =
                    SectionRuntime.declareColumn(generator, randomState, column, 65, 96, -4, 9);
            java.util.Arrays.sort(result.surface());
            java.util.Arrays.sort(result.air());
            helper.assertTrue(java.util.Arrays.equals(result.surface(), new int[] {-2, 4, 5}),
                    "Surface " + java.util.Arrays.toString(result.surface()));
            helper.assertTrue(java.util.Arrays.equals(result.air(), new int[] {-1, 6, 8}),
                    "Air " + java.util.Arrays.toString(result.air()));
        } finally {
            MaxYApi.registerFarSections(NoiseGeneratorSettings.OVERWORLD, previous);
        }
        helper.succeed();
    }

    /** The client sees through declared surface and air only; without a declaration nothing hides. */
    @GameTest(template = "empty")
    public static void onlyDeclaredSectionsAreSeenThrough(GameTestHelper helper) {
        ChunkPos column = new ChunkPos(-30005, 30009);
        int x = column.x;
        int z = column.z;
        try {
            helper.assertTrue(!ReceivedSections.solidWhenAbsent(x, z, 3), "No declaration hides nothing");
            // Level of 24 sections from section Y -4; Ys outside it are dropped.
            ReceivedSections.declare(column, SectionNetwork.sectionBits(new int[] {0, -40}, -4, 24),
                    SectionNetwork.sectionBits(new int[] {1, 2, 40}, -4, 24));
            helper.assertTrue(!ReceivedSections.solidWhenAbsent(x, z, 4), "Declared surface is seen through");
            helper.assertTrue(!ReceivedSections.solidWhenAbsent(x, z, 5) && ReceivedSections.declaredAir(x, z, 6),
                    "Declared air is seen through");
            helper.assertTrue(!ReceivedSections.declaredAir(x, z, 4) && !ReceivedSections.declaredAir(x, z, -1),
                    "Surface and below the level are not air");
            helper.assertTrue(ReceivedSections.solidWhenAbsent(x, z, 3) && ReceivedSections.solidWhenAbsent(x, z, 23),
                    "What neither set names is solid, below or above");
            ReceivedSections.wholeColumn(column);
            helper.assertTrue(!ReceivedSections.solidWhenAbsent(x, z, 3), "A vanilla chunk packet declares nothing");
        } finally {
            ReceivedSections.dropColumn(column);
        }
        helper.succeed();
    }

    /**
     * A ColumnNoiseWindow that contains the column's surface gives the full evaluation's
     * heightmaps and base height; the profile is exact inside the window, air above it, and
     * continues the window's bottom category below it. A window missing the noise range is refused. Own batch:
     * the window is registered for the overworld settings while the test runs.
     */
    /** A reader that took a sparse chunk's sections still has them after the chunk drops them. */
    @GameTest(template = "empty")
    public static void takenSectionsOutliveTheirRelease(GameTestHelper helper) {
        var biomes = helper.getLevel().registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        var live = new com.maxy.section.SectionTable();
        var held = new net.minecraft.world.level.chunk.LevelChunkSection(biomes);
        live.put(93, held);
        var taken = new com.maxy.section.TakenSections(live);
        live.remove(93);
        var added = new net.minecraft.world.level.chunk.LevelChunkSection(biomes);
        live.put(7, added);

        helper.assertTrue(taken.get(93) == held, "a dropped section is still readable");
        helper.assertTrue(taken.get(7) == added, "a section added later is readable");
        helper.assertTrue(java.util.Arrays.equals(taken.all().ys(), new int[] {7, 93}), "held then or now");
        var dropped = new java.util.ArrayList<Integer>();
        taken.forEachDropped((sectionY, section) -> dropped.add(sectionY));
        helper.assertTrue(dropped.equals(java.util.List.of(93)), "only the dropped one");
        helper.succeed();
    }

    /** A far view's generated chunk takes the column's saved, finished sections and nothing else. */
    @GameTest(template = "empty")
    public static void savedSectionsCoverAGeneratedChunk(GameTestHelper helper) throws java.io.IOException {
        ServerLevel level = helper.getLevel();
        var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        var chunk = new net.minecraft.world.level.chunk.ProtoChunk(new ChunkPos(7001, -7003),
                net.minecraft.world.level.chunk.UpgradeData.EMPTY, level, biomes, null);
        helper.assertTrue(com.maxy.section.ColumnSections.table(chunk) != null, "a sparse chunk");
        var storage = new com.maxy.section.store.SectionStorage(java.nio.file.Files.createTempDirectory("maxy-restore"),
                level.dimension(), level.registryAccess());
        try {
            var built = new net.minecraft.world.level.chunk.LevelChunkSection(biomes);
            built.setBlockState(1, 2, 3, net.minecraft.world.level.block.Blocks.RED_WOOL.defaultBlockState());
            for (var entry : java.util.Map.of(5, com.maxy.section.SectionStatus.FULL,
                    6, com.maxy.section.SectionStatus.FEATURES).entrySet()) {
                long pos = com.maxy.section.SectionPosKey.asLong(7001, entry.getKey(), -7003);
                var data = new com.maxy.section.store.SectionData(pos, entry.getValue());
                data.setSection(built);
                storage.save(pos, data);
            }
            storage.flush();
            com.maxy.section.ColumnSections.restoreSaved(chunk, storage);
        } finally {
            storage.close();
        }
        var table = com.maxy.section.ColumnSections.table(chunk);
        helper.assertTrue(java.util.Arrays.equals(table.ys(), new int[] {5}),
                "Sections " + java.util.Arrays.toString(table.ys()));
        helper.assertTrue(chunk.getBlockState(new net.minecraft.core.BlockPos(7001 * 16 + 1, 82, -7003 * 16 + 3))
                .is(net.minecraft.world.level.block.Blocks.RED_WOOL), "the saved block");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "maxyApiColumnNoise")
    public static void columnNoiseWindowBoundsColumnEvaluation(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(
                MultiNoiseBiomeSource.createFromPreset(registries
                        .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)),
                settings);
        RandomState randomState = RandomState.create(
                settings.value(), registries.lookupOrThrow(Registries.NOISE), level.getSeed());
        ChunkPos column = new ChunkPos(9000, 9000);

        ColumnMetadata full = ColumnMetadata.generate(level, column, generator, randomState, level.structureManager());
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        for (Heightmap.Types type : Heightmap.Types.values()) {
            for (int i = 0; i < ColumnMetadata.SURFACE_VALUE_COUNT; i++) {
                int height = full.height(type, i & 15, i >> 4);
                lowest = Math.min(lowest, height);
                highest = Math.max(highest, height);
            }
        }
        int windowMin = lowest - 48;
        int windowMax = highest + 96;
        helper.assertTrue(windowMin > level.getMinBuildHeight() + 8, "Test column's window must cut the noise range's bottom");

        ColumnNoiseWindow previous = MaxYApi.registerColumnNoiseWindow(NoiseGeneratorSettings.OVERWORLD,
                (pos, state) -> new ColumnNoiseWindow.Range(windowMin, windowMax));
        try {
            ColumnMetadata windowed = ColumnMetadata.generate(level, column, generator, randomState, level.structureManager());
            for (Heightmap.Types type : Heightmap.Types.values()) {
                for (int i = 0; i < ColumnMetadata.SURFACE_VALUE_COUNT; i++) {
                    helper.assertTrue(windowed.height(type, i & 15, i >> 4) == full.height(type, i & 15, i >> 4),
                            "Heightmap " + type + " differs at " + (i & 15) + "," + (i >> 4));
                }
            }
            int baseHeight = generator.getBaseHeight(column.getMinBlockX() + 3, column.getMinBlockZ() + 5,
                    Heightmap.Types.WORLD_SURFACE_WG, level, randomState);
            helper.assertTrue(baseHeight == full.height(Heightmap.Types.WORLD_SURFACE_WG, 3, 5),
                    "Windowed base height " + baseHeight + " differs from the column heightmap");

            ColumnNoiseProfile fullProfile = full.noiseProfile();
            ColumnNoiseProfile profile = windowed.noiseProfile();
            int bottom = Math.floorDiv(windowMin, 8) * 8;
            int top = (Math.floorDiv(windowMax, 8) + 1) * 8 - 1;
            helper.assertTrue(profile.maxY() == top, "Profile top " + profile.maxY() + ", expected " + top);
            for (int i = 0; i < ColumnMetadata.SURFACE_VALUE_COUNT; i++) {
                int x = i & 15;
                int z = i >> 4;
                for (int y = level.getMinBuildHeight(); y < level.getMaxBuildHeight(); y++) {
                    byte expected = y > top ? ColumnNoiseProfile.AIR
                            : y < bottom ? fullProfile.category(x, z, bottom)
                            : fullProfile.category(x, z, y);
                    if (profile.category(x, z, y) != expected) {
                        helper.fail("Profile category at " + x + "," + y + "," + z + " is "
                                + profile.category(x, z, y) + ", expected " + expected);
                    }
                }
            }

            MaxYApi.registerColumnNoiseWindow(NoiseGeneratorSettings.OVERWORLD,
                    (pos, state) -> new ColumnNoiseWindow.Range(5000, 5100));
            boolean refused = false;
            try {
                ColumnMetadata.generate(level, new ChunkPos(9001, 9000), generator, randomState, level.structureManager());
            } catch (IllegalStateException expected) {
                refused = true;
            }
            helper.assertTrue(refused, "A window outside the noise range must be refused");
            helper.assertTrue(SectionRuntime.takeRequestedCrash() != null, "A refused window must request the crash");
        } finally {
            MaxYApi.registerColumnNoiseWindow(NoiseGeneratorSettings.OVERWORLD, previous);
            SectionRuntime.takeRequestedCrash();
        }
        helper.succeed();
    }

    /**
     * Distant columns (Distant Horizons): they cover the level without gaps, their terrain is near the column
     * metadata's, and the generator's FarSections shape them, a declared surface section holding what the density
     * makes there. Own batch: the declaration is registered while the test runs.
     */
    @GameTest(template = "empty", timeoutTicks = 200, batch = "maxyApiFarColumns")
    public static void distantColumnsFollowFarSections(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer()
                .getLevel(com.maxy.section.generation.SectionWorldgenEntry.TALL_DIMENSION);
        helper.assertTrue(tall != null && tall.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator,
                "maxy_tall must be a loaded noise level");
        NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) tall.getChunkSource().getGenerator();
        RandomState randomState = tall.getChunkSource().randomState();
        ChunkPos chunk = new ChunkPos(9100, 9100);
        int x = chunk.getMinBlockX() + 5;
        int z = chunk.getMinBlockZ() + 9;
        var sampler = com.maxy.section.generation.FarColumnSampler.of(tall, false);
        helper.assertTrue(sampler != null, "maxy_tall must have distant columns");

        int[] heights = sampler.heights(x, z);
        int real = ColumnMetadata.generate(tall, chunk, generator, randomState, tall.structureManager())
                .height(Heightmap.Types.WORLD_SURFACE_WG, 5, 9);
        // Not interpolated between noise cells, so near rather than equal.
        helper.assertTrue(Math.abs(heights[1] - real) <= 16, "Top " + heights[1] + ", metadata " + real);

        // The per-column cache the sampler reads through gives the density's own values, column after column.
        var plain = randomState.router().finalDensity();
        var cached = com.maxy.section.generation.VanillaColumnWindows.cachePerColumn(plain);
        for (int i = 0; i < 4096; i++) {
            var at = new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(
                    x + i / 64 % 7 * 37, -64 + i % 64 * 5, z + i / 64 % 3 * 51);
            helper.assertTrue(cached.compute(at) == plain.compute(at), "Cached density differs at " + at);
        }

        // A section under the ground is declared air, another one surface.
        FarSections previous = MaxYApi.registerFarSections(
                generator.generatorSettings().unwrapKey().orElseThrow(), (pos, state, surface, air) -> {
                    air.add(-2);
                    surface.add(-3);
                });
        try {
            var column = sampler.column(x, z, heights[0], heights[1]).segments();
            int expected = tall.getMinBuildHeight();
            for (var segment : column) {
                helper.assertTrue(segment.bottom() == expected, "Gap below " + segment);
                expected = segment.top();
            }
            helper.assertTrue(expected == tall.getMaxBuildHeight(), "Column stops at " + expected);
            for (int y = -32; y < -16; y++) {
                helper.assertTrue(kind(column, y) == com.maxy.section.FarColumns.Kind.AIR, "Declared air at " + y);
            }
            var density = randomState.router().finalDensity();
            for (int y = -48; y < -32; y += 8) {
                boolean solid = density.compute(
                        new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(x, y, z)) > 0.0;
                helper.assertTrue(solid == (kind(column, y) == com.maxy.section.FarColumns.Kind.SOLID),
                        "Declared surface at " + y + " is " + kind(column, y));
            }
        } finally {
            MaxYApi.registerFarSections(generator.generatorSettings().unwrapKey().orElseThrow(), previous);
        }
        helper.succeed();
    }

    private static com.maxy.section.FarColumns.Kind kind(
            java.util.List<com.maxy.section.FarColumns.Segment> column, int y) {
        return column.stream().filter(segment -> segment.bottom() <= y && y < segment.top())
                .findFirst().orElseThrow().kind();
    }
}
