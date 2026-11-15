package com.maxy.section.generation;

import java.util.function.Supplier;

import net.minecraft.core.Registry;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;

/**
 * One-section neighbour facade used only for {@code ChunkGenerator.applyCarvers}.
 *
 * <p>Vanilla's carver loop asks each neighbouring chunk for its carver biome settings. It does not
 * read or write that chunk's sections. This facade therefore keeps a one-section height accessor
 * and forwards each biome request to the generator's biome source without caching one neighbour's
 * settings for all 17x17 positions.</p>
 */
final class CarverBiomeChunk extends ProtoChunk {
    CarverBiomeChunk(ChunkPos pos, Registry<Biome> biomes) {
        super(
                pos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(0, 16),
                biomes,
                null);
    }

    @Override
    public BiomeGenerationSettings carverBiome(Supplier<BiomeGenerationSettings> supplier) {
        return supplier.get();
    }
}
