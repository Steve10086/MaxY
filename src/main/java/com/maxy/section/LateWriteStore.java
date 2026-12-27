package com.maxy.section;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite;
import com.maxy.section.store.MaxYRegionFiles;
import com.maxy.section.store.SectionStorage;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * The late writes of unloaded columns, one record per column (the column the written section belongs to). A column
 * unloads and its late writes leave memory ({@link VanillaSectionDeferredWriteBus#parkColumn}); the level flushes them
 * here, and a column that loads again takes its record back. Keeps the same section records as {@link PendingWriteData}.
 */
final class LateWriteStore {
    static final String DIRECTORY_NAME = "maxy_late_writes";

    private final MaxYRegionFiles regionFiles;
    private final HolderGetter<Block> blocks;
    private final Set<String> knownRegions;

    LateWriteStore(Path worldRoot, ResourceKey<Level> dimension, HolderLookup.Provider registries) {
        Path root = worldRoot.resolve(DIRECTORY_NAME);
        Path dimensionRoot = SectionStorage.dimensionRoot(root, dimension);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                dimensionRoot);
        this.blocks = registries.lookupOrThrow(Registries.BLOCK);
        this.knownRegions = scanRegions(dimensionRoot);
    }

    private static Set<String> scanRegions(Path dir) {
        Set<String> regions = ConcurrentHashMap.newKeySet();
        if (!Files.isDirectory(dir)) {
            return regions;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "r.*.*.mca")) {
            for (Path file : files) {
                regions.add(file.getFileName().toString());
            }
        } catch (IOException ignored) {
        }
        return regions;
    }

    private static String regionKey(ChunkPos column) {
        return "r." + (column.x >> 5) + "." + (column.z >> 5) + ".mca";
    }

    /** The column's stored late writes, by section (empty when none are stored). */
    Map<Long, List<DeferredWrite>> read(ChunkPos column) throws IOException {
        if (this.knownRegions.isEmpty() || !this.knownRegions.contains(regionKey(column))) {
            return Map.of();
        }
        CompoundTag tag = this.regionFiles.read("", column.x, column.z);
        return tag == null ? Map.of() : PendingWriteData.readSections(tag, PendingWriteData.LATE_TAG, this.blocks);
    }

    /** Appends {@code writes} (by section) to the column's stored record. */
    void append(ChunkPos column, Map<Long, List<DeferredWrite>> writes) throws IOException {
        Map<Long, List<DeferredWrite>> merged = new LinkedHashMap<>(this.read(column));
        for (Map.Entry<Long, List<DeferredWrite>> entry : writes.entrySet()) {
            List<DeferredWrite> list = new ArrayList<>(merged.getOrDefault(entry.getKey(), List.of()));
            list.addAll(entry.getValue());
            merged.put(entry.getKey(), list);
        }
        CompoundTag tag = new CompoundTag();
        PendingWriteData.writeSections(tag, PendingWriteData.LATE_TAG, merged);
        this.knownRegions.add(regionKey(column));
        this.regionFiles.write("", column.x, column.z, tag);
    }

    /** Removes the column's record (its writes are back in memory). */
    void clear(ChunkPos column) throws IOException {
        if (!this.knownRegions.contains(regionKey(column))) {
            return;
        }
        this.regionFiles.write("", column.x, column.z, null);
    }

    void close() throws IOException {
        this.regionFiles.close();
    }
}
