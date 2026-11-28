package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * A {@link StructureManager} whose starts come from a column's structure index instead of loaded
 * chunks. Vanilla's Beardifier reads only {@code startsForStructure(chunkPos, predicate)}, so with
 * this manager the unmodified Beardifier runs off the server thread and loads nothing: the index
 * holds the starts the target column references (see {@link VanillaSectionStructureIndex}).
 * Same shape as {@code VanillaSectionFeatureDecoration}'s region-backed manager.
 */
public final class IndexStructureManager {
    private IndexStructureManager() {
    }

    /** {@code index} null: no structure can start near the column, so every query is empty. */
    public static StructureManager create(ServerLevel level, @javax.annotation.Nullable VanillaSectionStructureIndex index) {
        WorldOptions options = worldOptions(level);
        return new StructureManager(level, options, null) {
            @Override
            public List<StructureStart> startsForStructure(ChunkPos chunkPos, Predicate<Structure> predicate) {
                List<StructureStart> result = new ArrayList<>();
                if (index == null) {
                    return result;
                }
                for (Structure structure : index.structures()) {
                    if (predicate.test(structure)) {
                        result.addAll(index.startsForStructure(structure));
                    }
                }
                return result;
            }

            @Override
            public List<StructureStart> startsForStructure(SectionPos sectionPos, Structure structure) {
                return index == null ? List.of() : index.startsForStructure(structure);
            }

            @Override
            public boolean shouldGenerateStructures() {
                return options.generateStructures();
            }

            @Override
            public StructureStart getStructureAt(BlockPos pos, Structure structure) {
                if (index != null) {
                    for (StructureStart start : index.startsForStructure(structure)) {
                        if (start.getBoundingBox().isInside(pos)) {
                            return start;
                        }
                    }
                }
                return StructureStart.INVALID_START;
            }
        };
    }

    private static WorldOptions worldOptions(ServerLevel level) {
        MinecraftServer server = level.getServer();
        return server == null ? WorldOptions.defaultWithRandomSeed() : server.getWorldData().worldGenOptions();
    }
}
