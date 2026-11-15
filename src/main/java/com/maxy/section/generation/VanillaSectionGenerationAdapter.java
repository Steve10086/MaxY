package com.maxy.section.generation;

import java.util.List;
import java.util.Objects;

import com.maxy.section.SectionStatus;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;

public final class VanillaSectionGenerationAdapter {
    private VanillaSectionGenerationAdapter() {
    }

    public static boolean supports(ChunkGenerator generator) {
        return VanillaSectionGeneratorKind.of(generator).supported();
    }

    public static VanillaSectionGeneratorKind kind(ChunkGenerator generator) {
        return VanillaSectionGeneratorKind.of(generator);
    }

    public static void requireSupported(ChunkGenerator generator) {
        Objects.requireNonNull(generator, "generator");
        if (!supports(generator)) {
            throw new UnsupportedSectionGeneratorException(generator.getClass().getName());
        }
    }

    public static VanillaColumnGenerationContext columnContext(ColumnStore column) {
        Objects.requireNonNull(column, "column");
        ServerLevel level = (ServerLevel) column.getChunk().getLevel();
        ColumnMetadata metadata = ColumnMetadata.generate(level, column.getChunk().getPos());
        return new VanillaColumnGenerationContext(column, metadata);
    }

    public static List<SectionStatus> columnStageStatuses() {
        return List.of(
                SectionStatus.STRUCTURE_STARTS,
                SectionStatus.STRUCTURE_REFERENCES,
                SectionStatus.BIOMES);
    }

    public static VanillaColumnStageSnapshot snapshot(ColumnStore column) {
        Objects.requireNonNull(column, "column");
        VanillaColumnGenerationContext context = columnContext(column);
        int[] heights = new int[256];
        @SuppressWarnings("unchecked")
        Holder<Biome>[] biomes = new Holder[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int index = z * 16 + x;
                heights[index] = context.surfaceHeight(x, z);
                biomes[index] = context.surfaceBiome(x, z);
            }
        }

        return new VanillaColumnStageSnapshot(
                column.chunkKey(),
                heights,
                biomes,
                column.getStructureStarts().size(),
                column.getStructureReferences().size());
    }

    public static final class UnsupportedSectionGeneratorException extends IllegalArgumentException {
        public UnsupportedSectionGeneratorException(String generatorClass) {
            super("P3 does not support generator " + generatorClass + " without a section adapter");
        }
    }
}
