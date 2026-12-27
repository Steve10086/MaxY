package com.maxy.section;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.maxy.section.generation.VanillaSectionDeferredWriteBus;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite;
import com.maxy.section.store.MaxYRegionFiles;
import com.maxy.section.store.SectionStorage;
import com.mojang.logging.LogUtils;

import net.minecraft.Util;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * The pending writes of sections that nothing needs soon (their column is in no view's working set), one record per
 * target section, laid out like the section files (a region set per Y). A feature at the edge of the loaded area
 * writes into sections beyond it that may never generate in this visit; held in memory these grew with the distance
 * travelled. The bus spills them here and takes them back when the section drains
 * ({@link VanillaSectionDeferredWriteBus.Spill}).
 *
 * <p>Spills and deletes are queued asynchronously on {@link Util#ioPool()} via a serial {@link ProcessorMailbox}
 * with an in-memory pending overlay and a bounded recent-spill read cache, keeping region-file I/O off the server
 * tick thread during continuous movement while remaining linearizable for concurrent {@link #read} calls.</p>
 */
final class PendingSpillStore implements VanillaSectionDeferredWriteBus.Spill {
    static final String DIRECTORY_NAME = "maxy_spilled_writes";
    private static final String KEY = "writes";
    private static final int RECENT_CACHE_MAX = 1024;
    private static final Logger LOGGER = LogUtils.getLogger();

    private final MaxYRegionFiles regionFiles;
    private final HolderGetter<Block> blocks;
    private final ProcessorMailbox<Runnable> io;
    /** Pending writes/deletes not yet flushed to disk; newest per section. */
    private final ConcurrentHashMap<Long, PendingEntry> pending = new ConcurrentHashMap<>();
    /** Sections flushed to disk with non-empty data during this session. */
    private final Set<Long> knownDiskKeys = ConcurrentHashMap.newKeySet();
    /**
     * Bounded LRU of recently flushed spilled lists: sections spilled just outside a moving
     * player's view are drained seconds later from RAM without synchronous region-file I/O.
     */
    private final Map<Long, List<DeferredWrite>> recentSpilled = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, List<DeferredWrite>> eldest) {
                    return this.size() > RECENT_CACHE_MAX;
                }
            });
    /**
     * Exact region files {@code "<layer>/<r.x.z.mca>"} already present on disk at startup (from
     * previous sessions), avoiding region-file probes for unrelated coordinates on the same Y.
     */
    private final Set<String> legacyRegionFiles;

    private record PendingEntry(List<DeferredWrite> writes, boolean needsDiskMerge) {
    }

    PendingSpillStore(Path worldRoot, ResourceKey<Level> dimension, HolderLookup.Provider registries) {
        Path root = worldRoot.resolve(DIRECTORY_NAME);
        Path dimensionRoot = SectionStorage.dimensionRoot(root, dimension);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                dimensionRoot);
        this.blocks = registries.lookupOrThrow(Registries.BLOCK);
        this.io = ProcessorMailbox.create(Util.ioPool(), "maxy-spill-io-" + dimension.location());
        this.legacyRegionFiles = scanExistingRegions(dimensionRoot);
    }

    private static Set<String> scanExistingRegions(Path dimensionRoot) {
        Set<String> regions = ConcurrentHashMap.newKeySet();
        if (!Files.isDirectory(dimensionRoot)) {
            return regions;
        }
        try (DirectoryStream<Path> layers = Files.newDirectoryStream(dimensionRoot)) {
            for (Path layerDir : layers) {
                String layerName = layerDir.getFileName().toString();
                try {
                    Integer.parseInt(layerName);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (!Files.isDirectory(layerDir)) {
                    continue;
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(layerDir, "r.*.*.mca")) {
                    for (Path file : files) {
                        regions.add(layerName + "/" + file.getFileName());
                    }
                }
            }
        } catch (IOException exception) {
            LOGGER.warn("MaxY: failed to scan existing spill regions in {}", dimensionRoot, exception);
        }
        return regions;
    }

    private boolean mayExistOnDisk(long sectionKey) {
        if (this.knownDiskKeys.contains(sectionKey)) {
            return true;
        }
        if (this.legacyRegionFiles.isEmpty()) {
            return false;
        }
        int rx = SectionPosKey.x(sectionKey) >> 5;
        int rz = SectionPosKey.z(sectionKey) >> 5;
        return this.legacyRegionFiles.contains(SectionPosKey.y(sectionKey) + "/r." + rx + "." + rz + ".mca");
    }

    private List<DeferredWrite> readFromDisk(long sectionKey) throws IOException {
        CompoundTag tag = this.regionFiles.read(layer(sectionKey), SectionPosKey.x(sectionKey), SectionPosKey.z(sectionKey));
        if (tag == null) {
            return List.of();
        }
        Map<Long, List<DeferredWrite>> sections = PendingWriteData.readSections(tag, KEY, this.blocks);
        return sections.getOrDefault(sectionKey, List.of());
    }

    @Override
    public List<DeferredWrite> read(long sectionKey) throws IOException {
        PendingEntry entry = this.pending.get(sectionKey);
        if (entry != null && !entry.needsDiskMerge()) {
            return entry.writes();
        }
        List<DeferredWrite> cached = this.recentSpilled.get(sectionKey);
        if (cached != null) {
            return entry == null ? cached : VanillaSectionDeferredWriteBus.mergeLists(entry.writes(), cached, sectionKey);
        }
        if (!this.mayExistOnDisk(sectionKey)) {
            return entry == null ? List.of() : entry.writes();
        }
        List<DeferredWrite> disk = this.readFromDisk(sectionKey);
        if (entry == null) {
            return disk;
        }
        return VanillaSectionDeferredWriteBus.mergeLists(entry.writes(), disk, sectionKey);
    }

    @Override
    public void mergeWrite(long sectionKey, List<DeferredWrite> newer) {
        if (newer == null || newer.isEmpty()) {
            return;
        }
        List<DeferredWrite> copy = List.copyOf(newer);
        this.pending.compute(sectionKey, (ignored, existing) -> {
            if (existing == null) {
                List<DeferredWrite> cached = this.recentSpilled.get(sectionKey);
                if (cached != null) {
                    List<DeferredWrite> merged = VanillaSectionDeferredWriteBus.mergeLists(copy, cached, sectionKey);
                    return new PendingEntry(merged, false);
                }
                return new PendingEntry(copy, this.mayExistOnDisk(sectionKey));
            }
            List<DeferredWrite> merged = VanillaSectionDeferredWriteBus.mergeLists(copy, existing.writes(), sectionKey);
            return new PendingEntry(merged, existing.needsDiskMerge());
        });
        this.io.tell(() -> this.flushEntry(sectionKey));
    }

    @Override
    public void write(long sectionKey, @Nullable List<DeferredWrite> writes) {
        List<DeferredWrite> copy = (writes == null || writes.isEmpty()) ? List.of() : List.copyOf(writes);
        if (copy.isEmpty()) {
            this.recentSpilled.remove(sectionKey);
        } else {
            this.recentSpilled.put(sectionKey, copy);
        }
        this.pending.put(sectionKey, new PendingEntry(copy, false));
        this.io.tell(() -> this.flushEntry(sectionKey));
    }

    private void flushEntry(long sectionKey) {
        PendingEntry entry = this.pending.get(sectionKey);
        if (entry == null) {
            return;
        }
        try {
            List<DeferredWrite> toWrite = entry.writes();
            if (entry.needsDiskMerge() && this.mayExistOnDisk(sectionKey)) {
                List<DeferredWrite> disk = this.readFromDisk(sectionKey);
                if (!disk.isEmpty()) {
                    toWrite = VanillaSectionDeferredWriteBus.mergeLists(toWrite, disk, sectionKey);
                }
            }
            CompoundTag tag = null;
            if (!toWrite.isEmpty()) {
                tag = new CompoundTag();
                PendingWriteData.writeSections(tag, KEY, Map.of(sectionKey, toWrite));
                // Record before removing from pending so any reader that misses pending hits cache or disk.
                this.recentSpilled.put(sectionKey, toWrite);
                this.knownDiskKeys.add(sectionKey);
            } else {
                this.recentSpilled.remove(sectionKey);
            }
            this.regionFiles.write(layer(sectionKey), SectionPosKey.x(sectionKey), SectionPosKey.z(sectionKey), tag);
            if (tag == null) {
                this.knownDiskKeys.remove(sectionKey);
            }
            this.pending.remove(sectionKey, entry);
        } catch (Exception exception) {
            LOGGER.error("MaxY: failed to flush spilled pending writes for section {}", sectionKey, exception);
        }
    }

    private static String layer(long sectionKey) {
        return Integer.toString(SectionPosKey.y(sectionKey));
    }

    void close() throws IOException {
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        this.io.tell(() -> {
            for (Long key : List.copyOf(this.pending.keySet())) {
                this.flushEntry(key.longValue());
            }
            try {
                this.regionFiles.flush();
            } catch (IOException exception) {
                LOGGER.error("MaxY: failed to flush spilled pending writes on close", exception);
            }
            barrier.complete(null);
        });
        barrier.join();
        this.regionFiles.close();
    }
}
