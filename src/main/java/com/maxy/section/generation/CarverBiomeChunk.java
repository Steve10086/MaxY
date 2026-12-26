package com.maxy.section.generation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

import net.minecraft.core.Registry;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * One-section neighbour facade used only for {@code ChunkGenerator.applyCarvers}.
 *
 * <p>Vanilla's carver loop asks each neighbouring chunk for its carver biome settings. It does not
 * read or write that chunk's sections. This facade therefore keeps a one-section height accessor
 * and answers each biome request for the neighbour chunk the region last handed out.</p>
 *
 * <p>Vanilla caches the result on each neighbour {@code ProtoChunk} ({@code carverBiome}), so every
 * chunk's carver biome is sampled once. This facade is shared by all 17x17 neighbours and is
 * created per section, so the settings are cached per chunk position instead, shared by every
 * section (and worker thread) of the same {@link RandomState}. Without it each section re-sampled
 * 289 climate points.</p>
 */
final class CarverBiomeChunk extends ProtoChunk {
    // ponytail: bounded LRU per random state, ~16 sections' worth of 17x17 neighbourhoods.
    private static final int CACHE_CAPACITY = 1 << 16;
    private static final Map<RandomState, Map<Long, BiomeGenerationSettings>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Map<Long, BiomeGenerationSettings> cache;
    private long selectedChunk;
    private long lastChunk = Long.MIN_VALUE;
    private BiomeGenerationSettings lastSettings;

    CarverBiomeChunk(ChunkPos pos, Registry<Biome> biomes, RandomState randomState) {
        super(
                pos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(0, 16),
                biomes,
                null);
        this.cache = CACHE.computeIfAbsent(randomState, state -> new java.util.concurrent.ConcurrentHashMap<>());
    }

    /** Called by {@link SectionGenRegion#getChunk} before vanilla asks for the carver biome. */
    void select(int chunkX, int chunkZ) {
        this.selectedChunk = ChunkPos.asLong(chunkX, chunkZ);
    }

    @Override
    public BiomeGenerationSettings carverBiome(Supplier<BiomeGenerationSettings> supplier) {
        long chunk = this.selectedChunk;
        if (chunk == this.lastChunk && this.lastSettings != null) {
            return this.lastSettings;
        }
        // Lock-free: 24 workers hit this 289 times per section; a synchronized LRU serialized them.
        BiomeGenerationSettings cached = this.cache.get(chunk);
        if (cached != null) {
            this.lastChunk = chunk;
            this.lastSettings = cached;
            return cached;
        }
        BiomeGenerationSettings settings = supplier.get();
        if (this.cache.size() > CACHE_CAPACITY) {
            // ponytail: wholesale clear instead of LRU; values are cheap to recompute.
            this.cache.clear();
        }
        this.cache.put(chunk, settings);
        this.lastChunk = chunk;
        this.lastSettings = settings;
        return settings;
    }
}
