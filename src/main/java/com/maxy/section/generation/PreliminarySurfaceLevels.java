package com.maxy.section.generation;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import javax.annotation.Nullable;

import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Full-height {@code NoiseChunk.preliminarySurfaceLevel} for section-bounded noise chunks.
 *
 * <p>Vanilla computes the preliminary surface by scanning {@code initialDensityWithoutJaggedness}
 * down the NoiseChunk's own Y range. A section NoiseChunk only spans 16 blocks, so the scan
 * starts at the section top: sections below the surface report their own top as the surface
 * (grass/dirt rules fire on cave floors) and sections above it report none (terrain poking into
 * them gets no grass/dirt, cutting the soil layer at the boundary). Aquifers sample the same
 * value. {@code NoiseChunkMixin} keeps vanilla's scan but widens its bounds to the level-clamped
 * generator noise range a whole-chunk NoiseChunk would use, and shares results per quart column.</p>
 *
 * <p>Cost: one scan of {@code noiseHeight / cellHeight} density samples per quart column, shared
 * by every section of every column that asks for it (the same class of cost as the column
 * heightmap sampler). The value is pure in (x, z) for a {@link RandomState}, so the cache is per
 * random state and bounded; it is safe to use from worker threads.</p>
 */
public final class PreliminarySurfaceLevels {
    /** Implemented by {@code NoiseChunkMixin}. */
    public interface Target {
        void maxy$setPreliminarySurfaceLevels(@Nullable PreliminarySurfaceLevels levels);
    }

    public static final int MISSING = Integer.MIN_VALUE;
    // ponytail: bounded cache of quart columns (~16 per chunk column, ~4k columns), cleared when full.
    private static final int CAPACITY = 1 << 16;
    private static final Map<RandomState, PreliminarySurfaceLevels> BY_RANDOM_STATE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final int minY;
    private final int height;
    // Lock-free: aquifers on every worker query it; a synchronized LRU serialized them.
    private final java.util.concurrent.ConcurrentHashMap<Long, Integer> cache = new java.util.concurrent.ConcurrentHashMap<>();

    private PreliminarySurfaceLevels(NoiseSettings noiseSettings) {
        this.minY = noiseSettings.minY();
        this.height = noiseSettings.height();

    }

    /**
     * Makes {@code noiseChunk} scan the preliminary surface over the full noise range of
     * {@code level}, as a whole-chunk NoiseChunk built for that level would.
     */
    public static NoiseChunk install(
            NoiseChunk noiseChunk,
            RandomState randomState,
            NoiseGeneratorSettings settings,
            LevelHeightAccessor level) {
        PreliminarySurfaceLevels levels = BY_RANDOM_STATE.computeIfAbsent(randomState, state ->
                new PreliminarySurfaceLevels(settings.noiseSettings().clampToHeightAccessor(level)));
        ((Target) noiseChunk).maxy$setPreliminarySurfaceLevels(levels);
        return noiseChunk;
    }

    public int minY() {
        return this.minY;
    }

    public int height() {
        return this.height;
    }

    /** Cached value for a packed quart column, or {@link #MISSING}. */
    public int cached(long packedColumnPos) {
        Integer value = this.cache.get(packedColumnPos);
        return value == null ? MISSING : value;
    }

    public void store(long packedColumnPos, int level) {
        if (this.cache.size() > CAPACITY) {
            // ponytail: wholesale clear instead of LRU; one scan per quart column to refill.
            this.cache.clear();
        }
        this.cache.put(packedColumnPos, level);
    }
}
