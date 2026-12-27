package com.maxy.section.store;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.Util;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * Persisted CARVERS snapshots of an unloaded column's generated sections. FEATURES reads them
 * (its own and its neighbours'), and CARVERS is deterministic, so a reloaded column restores them
 * instead of regenerating NOISE..CARVERS. One record per column: the section Y of each snapshot
 * mapped to its {@link SectionSerializer} bytes. A column's record is rewritten whole on every
 * unload, so it always matches what the window held; an empty column deletes it.
 *
 * <p>Same queueing as {@link SectionStorage}: serialized by the caller, written by a serial IO
 * mailbox, and reads see a queued write first.</p>
 */
public final class CarverSnapshotStorage implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DIRECTORY_NAME = "maxy_carver_snapshots";
    /** Region-file layer: the whole store is one folder, one record per column. */
    private static final String LAYER = "carvers";
    private static final String KEY_PREFIX = "y";

    private final MaxYRegionFiles regionFiles;
    private final Registry<Biome> biomes;
    private final Map<Long, PendingWrite> pending = new ConcurrentHashMap<>();
    private final Set<String> knownRegions;
    private final ProcessorMailbox<Runnable> io;

    private record PendingWrite(@Nullable CompoundTag tag) {
    }

    public CarverSnapshotStorage(Path worldRoot, ResourceKey<Level> dimension, Registry<Biome> biomes) {
        Path root = Objects.requireNonNull(worldRoot, "worldRoot").resolve(DIRECTORY_NAME);
        Path dimensionRoot = SectionStorage.dimensionRoot(root, dimension);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                dimensionRoot);
        this.biomes = Objects.requireNonNull(biomes, "biomes");
        this.knownRegions = scanRegions(dimensionRoot.resolve(LAYER));
        this.io = ProcessorMailbox.create(Util.ioPool(), "maxy-carver-io-" + dimension.location());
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

    private static String regionKey(ChunkPos pos) {
        return "r." + (pos.x >> 5) + "." + (pos.z >> 5) + ".mca";
    }

    /** The snapshots as one column record; serialized here, on the caller's thread. */
    public static CompoundTag encode(Map<Integer, LevelChunkSection> snapshots) {
        CompoundTag tag = new CompoundTag();
        for (Map.Entry<Integer, LevelChunkSection> entry : snapshots.entrySet()) {
            tag.putByteArray(KEY_PREFIX + entry.getKey(), SectionSerializer.encodeSection(entry.getValue()));
        }
        return tag;
    }

    /** Queues a column's record, or deletes it when {@code tag} is null. */
    public void save(ChunkPos pos, @Nullable CompoundTag tag) {
        if (tag != null) {
            this.knownRegions.add(regionKey(pos));
        }
        this.enqueue(pos.toLong(), new PendingWrite(tag));
    }

    /** Reads the raw column carver-snapshot NBT tag (safe to call off the server thread). */
    @Nullable
    public CompoundTag loadRawTag(ChunkPos pos) {
        long key = pos.toLong();
        PendingWrite write = this.pending.get(key);
        if (write != null) {
            return write.tag();
        }
        if (this.knownRegions.isEmpty() || !this.knownRegions.contains(regionKey(pos))) {
            return null;
        }
        try {
            return this.regionFiles.read(LAYER, pos.x, pos.z);
        } catch (IOException exception) {
            LOGGER.error("Failed to read MaxY carver snapshots of {}", pos, exception);
            return null;
        }
    }

    /** Decodes only those section Ys for which {@code wantSectionY} returns true. */
    public Map<Integer, LevelChunkSection> decodeFiltered(
            ChunkPos pos,
            @Nullable CompoundTag tag,
            @Nullable IntPredicate wantSectionY) {
        if (tag == null || tag.isEmpty()) {
            return Map.of();
        }
        Map<Integer, LevelChunkSection> snapshots = null;
        for (String name : tag.getAllKeys()) {
            if (!name.startsWith(KEY_PREFIX)) {
                continue;
            }
            int sectionY;
            try {
                sectionY = Integer.parseInt(name.substring(KEY_PREFIX.length()));
            } catch (NumberFormatException exception) {
                LOGGER.error("Failed to parse MaxY carver snapshot key {} of {}", name, pos, exception);
                continue;
            }
            if (wantSectionY != null && !wantSectionY.test(sectionY)) {
                continue;
            }
            try {
                if (snapshots == null) {
                    snapshots = new HashMap<>();
                }
                snapshots.put(sectionY, SectionSerializer.decodeSection(tag.getByteArray(name), this.biomes));
            } catch (RuntimeException exception) {
                LOGGER.error("Failed to decode MaxY carver snapshot {} of {}", name, pos, exception);
            }
        }
        return snapshots == null ? Map.of() : snapshots;
    }

    /** The column's snapshots by section Y; empty when there is no record or it cannot be read. */
    public Map<Integer, LevelChunkSection> load(ChunkPos pos) {
        return this.decodeFiltered(pos, this.loadRawTag(pos), null);
    }

    /**
     * Waits until every queued write is on disk. Returns false when a write still failed; its
     * record stays pending (and readable).
     */
    public boolean flush() {
        return this.flush(FLUSH_WAIT_SECONDS);
    }

    /** Server-thread callers wait this long at most (see SectionStorage.flush). */
    private static final long FLUSH_WAIT_SECONDS = 20;

    /** Waits for the queued writes; {@code waitSeconds <= 0} waits without a limit (level close). */
    private boolean flush(long waitSeconds) {
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        this.io.tell(() -> {
            for (Long key : java.util.List.copyOf(this.pending.keySet())) {
                this.writePending(key);
            }
            try {
                this.regionFiles.flush();
            } catch (IOException exception) {
                LOGGER.error("Failed to flush MaxY carver snapshot region files", exception);
            }
            barrier.complete(null);
        });
        try {
            if (waitSeconds > 0) {
                barrier.get(waitSeconds, java.util.concurrent.TimeUnit.SECONDS);
            } else {
                barrier.join();
            }
        } catch (java.util.concurrent.TimeoutException timeout) {
            LOGGER.error("MaxY: carver snapshot writes did not finish within {} s ({} pending)", waitSeconds, this.pending.size());
            return false;
        } catch (InterruptedException | java.util.concurrent.ExecutionException failure) {
            Thread.currentThread().interrupt();
            LOGGER.error("MaxY: waiting for carver snapshot writes failed", failure);
            return false;
        }
        return this.pending.isEmpty();
    }

    /** Flushes, then closes the region files (level unload). */
    @Override
    public void close() {
        this.flush(0);
        try {
            this.regionFiles.close();
        } catch (IOException exception) {
            LOGGER.error("Failed to close MaxY carver snapshot region files", exception);
        }
    }

    private void enqueue(long columnKey, PendingWrite write) {
        this.pending.put(columnKey, write);
        this.io.tell(() -> this.writePending(columnKey));
    }

    /** IO thread. Writes the newest pending record; a newer one queued meanwhile has its own task. */
    private void writePending(long columnKey) {
        PendingWrite write = this.pending.get(columnKey);
        if (write == null) {
            return;
        }
        ChunkPos pos = new ChunkPos(columnKey);
        try {
            this.regionFiles.write(LAYER, pos.x, pos.z, write.tag());
            this.pending.remove(columnKey, write);
        } catch (Exception exception) {
            LOGGER.error("Failed to write MaxY carver snapshots of {}", pos, exception);
        }
    }
}
