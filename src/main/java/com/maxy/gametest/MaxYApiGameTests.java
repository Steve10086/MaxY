package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;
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
     * A ColumnNoiseWindow that contains the column's surface gives the full evaluation's
     * heightmaps and base height; the profile is exact inside the window, air above it, and
     * continues the window's bottom category below it. A window missing the noise range is refused. Own batch:
     * the window is registered for the overworld settings while the test runs.
     */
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
}
