package com.maxy.gametest;

import java.util.EnumMap;
import java.util.Map;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseProvider;
import com.maxy.api.MaxYApi;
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
     * A registered ColumnNoiseProvider replaces MaxY's full-column evaluation for its noise
     * settings, and data that does not match the declared shape is rejected instead of generating.
     * Own batch: the provider is registered for the overworld settings while the test runs.
     */
    @GameTest(template = "empty", timeoutTicks = 100, batch = "maxyApiColumnNoise")
    public static void columnNoiseProviderReplacesFullEvaluation(GameTestHelper helper) {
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

        ColumnNoiseProvider fixed = request -> {
            Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
            for (Heightmap.Types type : Heightmap.Types.values()) {
                int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
                java.util.Arrays.fill(values, 77);
                heights.put(type, values);
            }
            ColumnNoiseProfile.Builder profile = new ColumnNoiseProfile.Builder(request.noiseRange().minY());
            return new ColumnNoiseProvider.Data(heights, profile.build());
        };
        ColumnNoiseProvider previous = MaxYApi.registerColumnNoiseProvider(NoiseGeneratorSettings.OVERWORLD, fixed);
        try {
            ColumnMetadata metadata = ColumnMetadata.generate(
                    level, column, generator, randomState, level.structureManager());
            helper.assertTrue(metadata.height(Heightmap.Types.WORLD_SURFACE_WG, 3, 5) == 77,
                    "Expected the provider's heightmap, got " + metadata.height(Heightmap.Types.WORLD_SURFACE_WG, 3, 5));
            helper.assertTrue(metadata.height(Heightmap.Types.OCEAN_FLOOR_WG, 15, 0) == 77,
                    "Expected every heightmap type from the provider");

            MaxYApi.registerColumnNoiseProvider(NoiseGeneratorSettings.OVERWORLD, request ->
                    new ColumnNoiseProvider.Data(Map.of(Heightmap.Types.WORLD_SURFACE_WG, new int[3]),
                            new ColumnNoiseProfile.Builder(request.noiseRange().minY()).build()));
            boolean rejected = false;
            try {
                ColumnMetadata.generate(level, column, generator, randomState, level.structureManager());
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            helper.assertTrue(rejected, "Malformed provider data must be rejected");
        } finally {
            MaxYApi.registerColumnNoiseProvider(NoiseGeneratorSettings.OVERWORLD, previous);
        }
        helper.succeed();
    }
}
