package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.section.SectionPosKey;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

public final class VanillaColumnGenerationContext {
    private static final Heightmap.Types SURFACE = Heightmap.Types.WORLD_SURFACE;

    private final ColumnStore column;
    private final ColumnGenerationContext cache;

    public VanillaColumnGenerationContext(ColumnStore column) {
        this.column = Objects.requireNonNull(column, "column");
        this.cache = new ColumnGenerationContext(column.chunkKey());
    }

    public ColumnStore column() {
        return this.column;
    }

    public ColumnGenerationContext cache() {
        return this.cache;
    }

    public int surfaceHeight(int localX, int localZ) {
        long key = SectionPosKey.asLong(localX, 0, localZ);
        return this.cache.computeIfAbsent(key, () -> this.column.getHeight(SURFACE, localX, localZ));
    }

    public Holder<Biome> surfaceBiome(int localX, int localZ) {
        long key = SectionPosKey.asLong(localX, -1, localZ);
        return this.cache.computeIfAbsent(key, () -> {
            int height = this.surfaceHeight(localX, localZ);
            BlockPos pos = new BlockPos(
                    this.column.getChunk().getPos().getMinBlockX() + localX,
                    height,
                    this.column.getChunk().getPos().getMinBlockZ() + localZ);
            return this.column.getBiomeAt(pos.getX(), pos.getY(), pos.getZ());
        });
    }

    public int minSection() {
        return this.column.getMinSection();
    }

    public int maxSection() {
        return this.column.getMaxSection();
    }

    public int cachedEntryCount() {
        return this.cache.cachedEntryCount();
    }
}
