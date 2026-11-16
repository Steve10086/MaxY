package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Read-only source of final block state for generated sections and already-loaded columns.
 *
 * <p>Implementations must never create, load, or generate a chunk. A {@code null} block result
 * means the final state is unavailable. Column/section capability queries are used by the strict
 * {@code FEATURES} preflight. The production source consults the level's
 * {@link VanillaSectionGeneratedWindow} first, then {@link SectionRuntime}/{@link ColumnStore} and
 * {@code ServerChunkCache.getChunkNow}; it does not add tickets or request generation.</p>
 */
public interface VanillaSectionFinalStateSource {
    @Nullable
    BlockState getBlockState(int blockX, int blockY, int blockZ);

    default boolean hasFinalColumn(ChunkPos chunkPos) {
        return false;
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
        private static final SectionStatus MINIMUM_FINAL_STATUS = SectionStatus.CARVERS;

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
            if (runtime != null) {
                LevelChunkSection generated = runtime.getGeneratedSection(sectionPos, MINIMUM_FINAL_STATUS);
                if (generated != null) {
                    return generated.getBlockState(blockX & 15, blockY & 15, blockZ & 15);
                }

                LevelChunkSection stored = runtime.getStoredSection(sectionPos.asLong());
                if (stored != null) {
                    return stored.getBlockState(blockX & 15, blockY & 15, blockZ & 15);
                }
            }

            int chunkX = SectionPos.blockToSectionCoord(blockX);
            int chunkZ = SectionPos.blockToSectionCoord(blockZ);
            LevelChunk chunk = this.loadedColumn(chunkX, chunkZ);
            return chunk == null ? null : chunk.getBlockState(new BlockPos(blockX, blockY, blockZ));
        }

        @Override
        public boolean hasFinalColumn(ChunkPos chunkPos) {
            return this.loadedColumn(chunkPos.x, chunkPos.z) != null;
        }

        @Override
        public boolean hasFinalSection(SectionPos sectionPos) {
            SectionRuntime runtime = SectionRuntime.get(this.level);
            if (runtime == null) {
                return false;
            }
            long pos = sectionPos.asLong();
            return runtime.hasGeneratedSection(sectionPos, MINIMUM_FINAL_STATUS)
                    || runtime.hasStoredSection(pos, MINIMUM_FINAL_STATUS);
        }

        @Nullable
        private LevelChunkSection generatedSection(int blockX, int blockY, int blockZ) {
            SectionRuntime runtime = SectionRuntime.get(this.level);
            if (runtime == null) {
                return null;
            }

            SectionPos sectionPos = SectionPos.of(
                    SectionPos.blockToSectionCoord(blockX),
                    SectionPos.blockToSectionCoord(blockY),
                    SectionPos.blockToSectionCoord(blockZ));
            return runtime.getGeneratedSection(sectionPos, MINIMUM_FINAL_STATUS);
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
