package com.maxy.api;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

/**
 * Entry point of MaxY's generator API. Each batch declares, as an interface, which column-level
 * values a generator may supply in place of MaxY's full-column evaluation.
 *
 * <ul>
 *   <li>Batch 1: {@link ColumnNoiseProvider} (heightmaps and the NOISE-stage profile).</li>
 * </ul>
 */
public final class MaxYApi {
    /**
     * Largest noise range (blocks, after clamping to the level) MaxY evaluates in full for one
     * column. A managed dimension above it without a {@link ColumnNoiseProvider} crashes the server
     * when a player enters it or generation is requested there, before anything is generated.
     */
    public static final int MAX_FULL_EVALUATION_NOISE_HEIGHT = 2048;

    private static final Map<ResourceKey<NoiseGeneratorSettings>, ColumnNoiseProvider> COLUMN_NOISE =
            new ConcurrentHashMap<>();

    private MaxYApi() {
    }

    /**
     * Registers {@code provider} for every noise generator using {@code settings}; register during
     * mod construction or common setup. Returns the provider it replaces, if any.
     */
    @Nullable
    public static ColumnNoiseProvider registerColumnNoiseProvider(
            ResourceKey<NoiseGeneratorSettings> settings, @Nullable ColumnNoiseProvider provider) {
        Objects.requireNonNull(settings, "settings");
        return provider == null ? COLUMN_NOISE.remove(settings) : COLUMN_NOISE.put(settings, provider);
    }

    /** The provider for {@code generator}'s registered noise settings; inline settings have none. */
    @Nullable
    public static ColumnNoiseProvider columnNoiseProvider(NoiseBasedChunkGenerator generator) {
        return generator.generatorSettings().unwrapKey().map(COLUMN_NOISE::get).orElse(null);
    }
}
