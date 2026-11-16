package com.maxy.section.generation;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;

import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;

public final class VanillaSectionGenerationAdapter {
    private VanillaSectionGenerationAdapter() {
    }

    public static boolean supports(ChunkGenerator generator) {
        VanillaSectionGeneratorKind kind = VanillaSectionGeneratorKind.of(generator);
        if (!kind.supported()) {
            return false;
        }
        return kind != VanillaSectionGeneratorKind.NOISE
                || !overridesBiomeDecoration(generator);
    }

    public static VanillaSectionGeneratorKind kind(ChunkGenerator generator) {
        return VanillaSectionGeneratorKind.of(generator);
    }

    public static void requireSupported(ChunkGenerator generator) {
        Objects.requireNonNull(generator, "generator");
        if (!supports(generator)) {
            String reason = overridesBiomeDecoration(generator)
                    ? " (applyBiomeDecoration override requires the P3-B feature-ownership adapter)"
                    : "";
            throw new UnsupportedSectionGeneratorException(generator.getClass().getName() + reason);
        }
    }

    /**
     * P3's section-owned feature path is the vanilla feature algorithm for the supported vanilla
     * generators. A subclass that overrides {@code applyBiomeDecoration} carries a different
     * feature-placement contract and must not be silently driven by the P3 clone. It is rejected
     * until the P3-B feature-ownership adapter exists.
     */
    private static boolean overridesBiomeDecoration(ChunkGenerator generator) {
        try {
            Method method = generator.getClass().getMethod(
                    "applyBiomeDecoration",
                    WorldGenLevel.class,
                    ChunkAccess.class,
                    StructureManager.class);
            return method.getDeclaringClass() != ChunkGenerator.class;
        } catch (NoSuchMethodException exception) {
            return true;
        }
    }

    public static VanillaColumnGenerationContext columnContext(ColumnStore column) {
        Objects.requireNonNull(column, "column");
        ServerLevel level = (ServerLevel) column.getChunk().getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            throw new ColumnMetadataUnavailableException(
                    column.chunkKey(), "no MaxY runtime is registered for the level");
        }
        ColumnMetadata metadata = runtime.getColumnMetadata(column.chunkKey());
        return new VanillaColumnGenerationContext(column, metadata, runtime::getColumnMetadata);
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
