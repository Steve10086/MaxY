package com.maxy.section;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import com.maxy.section.generation.VanillaSectionDeferredWriteBus;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite;
import com.maxy.section.store.MaxYRegionFiles;
import com.maxy.section.store.SectionStorage;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * The pending writes of sections that nothing needs soon (their column is in no view's working set), one record per
 * target section, laid out like the section files (a region set per Y). A feature at the edge of the loaded area
 * writes into sections beyond it that may never generate in this visit; held in memory these grew with the distance
 * travelled. The bus spills them here and takes them back when the section drains
 * ({@link VanillaSectionDeferredWriteBus.Spill}).
 */
final class PendingSpillStore implements VanillaSectionDeferredWriteBus.Spill {
    static final String DIRECTORY_NAME = "maxy_spilled_writes";
    private static final String KEY = "writes";

    private final MaxYRegionFiles regionFiles;
    private final HolderGetter<Block> blocks;

    PendingSpillStore(Path worldRoot, ResourceKey<Level> dimension, HolderLookup.Provider registries) {
        Path root = worldRoot.resolve(DIRECTORY_NAME);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                SectionStorage.dimensionRoot(root, dimension));
        this.blocks = registries.lookupOrThrow(Registries.BLOCK);
    }

    @Override
    public List<DeferredWrite> read(long sectionKey) throws IOException {
        CompoundTag tag = this.regionFiles.read(layer(sectionKey), SectionPosKey.x(sectionKey), SectionPosKey.z(sectionKey));
        if (tag == null) {
            return List.of();
        }
        Map<Long, List<DeferredWrite>> sections = PendingWriteData.readSections(tag, KEY, this.blocks);
        return sections.getOrDefault(sectionKey, List.of());
    }

    @Override
    public void write(long sectionKey, @Nullable List<DeferredWrite> writes) throws IOException {
        CompoundTag tag = null;
        if (writes != null && !writes.isEmpty()) {
            tag = new CompoundTag();
            PendingWriteData.writeSections(tag, KEY, Map.of(sectionKey, writes));
        }
        this.regionFiles.write(layer(sectionKey), SectionPosKey.x(sectionKey), SectionPosKey.z(sectionKey), tag);
    }

    private static String layer(long sectionKey) {
        return Integer.toString(SectionPosKey.y(sectionKey));
    }

    void close() throws IOException {
        this.regionFiles.close();
    }
}
