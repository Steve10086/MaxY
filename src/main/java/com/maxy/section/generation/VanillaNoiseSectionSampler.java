package com.maxy.section.generation;

import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.RandomState;

public final class VanillaNoiseSectionSampler {
    private VanillaNoiseSectionSampler() {
    }

    public static LevelChunkSection sample(ServerLevel level, long sectionPos) {
        VanillaSectionGenerationAdapter.requireSupported(level.getChunkSource().getGenerator());

        int sectionX = SectionPos.x(sectionPos);
        int sectionZ = SectionPos.z(sectionPos);
        int minX = SectionPos.sectionToBlockCoord(sectionX);
        int minZ = SectionPos.sectionToBlockCoord(sectionZ);
        RandomState randomState = level.getChunkSource().randomState();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);

        return sample(
                biomes,
                sectionPos,
                (blockX, blockZ) -> level.getChunkSource().getGenerator()
                        .getBaseColumn(blockX, blockZ, level, randomState));
    }

    public static LevelChunkSection sample(
            Registry<Biome> biomes,
            long sectionPos,
            NoiseColumnSampler sampler) {
        int sectionX = SectionPos.x(sectionPos);
        int sectionY = SectionPos.y(sectionPos);
        int sectionZ = SectionPos.z(sectionPos);
        int minX = SectionPos.sectionToBlockCoord(sectionX);
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        int minZ = SectionPos.sectionToBlockCoord(sectionZ);
        LevelChunkSection target = new LevelChunkSection(biomes);

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                NoiseColumn column = sampler.sample(minX + x, minZ + z);
                for (int y = 0; y < 16; y++) {
                    BlockState state = column.getBlock(minY + y);
                    if (state != null) {
                        target.setBlockState(x, y, z, state, false);
                    }
                }
            }
        }

        return target;
    }

    @FunctionalInterface
    public interface NoiseColumnSampler {
        NoiseColumn sample(int blockX, int blockZ);
    }
}
