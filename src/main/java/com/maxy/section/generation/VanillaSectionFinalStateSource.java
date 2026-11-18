package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.section.SectionRuntime;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Read-only source of the neighbour block state section stages may depend on.
 *
 * <p>Implementations must never create, load, or generate a chunk. A {@code null} block result
 * means the state is unavailable. The production source returns only the CARVERS-stage snapshot
 * held in the level's {@link VanillaSectionGeneratedWindow}: FEATURES of a section must read
 * deterministic input, never neighbours' own features, late writes, player edits, or the
 * placeholder air a loaded {@code LevelChunk} reports for sections that are not generated yet.
 * The scheduler guarantees that snapshot for every FEATURES dependency.</p>
 */
public interface VanillaSectionFinalStateSource {
    @Nullable
    BlockState getBlockState(int blockX, int blockY, int blockZ);

    default boolean hasFinalColumn(ChunkPos chunkPos) {
        return false;
    }

    /**
     * Whether {@link #section} answers whole sections. Callers then fetch each section once and
     * read its blocks directly instead of calling {@link #getBlockState} per block.
     */
    default boolean providesSections() {
        return false;
    }

    /** The whole section, or null when unavailable; only meaningful if {@link #providesSections}. */
    @Nullable
    default LevelChunkSection section(SectionPos sectionPos) {
        return null;
    }

    default boolean hasFinalSection(SectionPos sectionPos) {
        return this.hasFinalColumn(sectionPos.chunk());
    }

    static VanillaSectionFinalStateSource unavailable() {
        return (blockX, blockY, blockZ) -> null;
    }

    static VanillaSectionFinalStateSource loadedColumns(ServerLevel level) {
        return new LoadedColumns(level);
    }

    final class LoadedColumns implements VanillaSectionFinalStateSource {
        private final ServerLevel level;

        private LoadedColumns(ServerLevel level) {
            this.level = Objects.requireNonNull(level, "level");
        }

        @Override
        @Nullable
        public BlockState getBlockState(int blockX, int blockY, int blockZ) {
            if (this.level.isOutsideBuildHeight(blockY)) {
                return null;
            }

            SectionPos sectionPos = SectionPos.of(
                    SectionPos.blockToSectionCoord(blockX),
                    SectionPos.blockToSectionCoord(blockY),
                    SectionPos.blockToSectionCoord(blockZ));
            SectionRuntime runtime = SectionRuntime.get(this.level);
            LevelChunkSection carvers = runtime == null
                    ? null
                    : runtime.generatedSectionWindow().getCarversSection(sectionPos);
            return carvers == null ? null : carvers.getBlockState(blockX & 15, blockY & 15, blockZ & 15);
        }

        @Override
        public boolean hasFinalColumn(ChunkPos chunkPos) {
            return this.loadedColumn(chunkPos.x, chunkPos.z) != null;
        }

        @Override
        public boolean providesSections() {
            return true;
        }

        @Override
        @Nullable
        public LevelChunkSection section(SectionPos sectionPos) {
            SectionRuntime runtime = SectionRuntime.get(this.level);
            return runtime == null ? null : runtime.generatedSectionWindow().getCarversSection(sectionPos);
        }

        @Override
        public boolean hasFinalSection(SectionPos sectionPos) {
            SectionRuntime runtime = SectionRuntime.get(this.level);
            if (runtime == null) {
                return false;
            }
            return runtime.generatedSectionWindow().getCarversSection(sectionPos) != null;
        }

        @Nullable
        private LevelChunk loadedColumn(int chunkX, int chunkZ) {
            SectionRuntime runtime = SectionRuntime.get(this.level);
            if (runtime != null) {
                ColumnStore column = runtime.getColumnStore(ChunkPos.asLong(chunkX, chunkZ));
                if (column != null) {
                    return column.getChunk();
                }
            }

            return this.level.getChunkSource().getChunkNow(chunkX, chunkZ);
        }
    }
}
