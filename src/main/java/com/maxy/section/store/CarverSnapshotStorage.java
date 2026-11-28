package com.maxy.section.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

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
    private final ProcessorMailbox<Runnable> io;

    private record PendingWrite(@Nullable CompoundTag tag) {
    }

    public CarverSnapshotStorage(Path worldRoot, ResourceKey<Level> dimension, Registry<Biome> biomes) {
        Path root = Objects.requireNonNull(worldRoot, "worldRoot").resolve(DIRECTORY_NAME);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                SectionStorage.dimensionRoot(root, dimension));
        this.biomes = Objects.requireNonNull(biomes, "biomes");
        this.io = ProcessorMailbox.create(Util.ioPool(), "maxy-carver-io-" + dimension.location());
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
        this.enqueue(pos.toLong(), new PendingWrite(tag));
    }

    /** The column's snapshots by section Y; empty when there is no record or it cannot be read. */
    public Map<Integer, LevelChunkSection> load(ChunkPos pos) {
        long key = pos.toLong();
        PendingWrite write = this.pending.get(key);
        CompoundTag tag;
        try {
            tag = write != null ? write.tag() : this.regionFiles.read(LAYER, pos.x, pos.z);
        } catch (IOException exception) {
            LOGGER.error("Failed to read MaxY carver snapshots of {}", pos, exception);
            return Map.of();
        }
        if (tag == null) {
            return Map.of();
        }
        Map<Integer, LevelChunkSection> snapshots = new HashMap<>();
        for (String name : tag.getAllKeys()) {
            if (!name.startsWith(KEY_PREFIX)) {
                continue;
            }
            try {
                snapshots.put(
                        Integer.parseInt(name.substring(KEY_PREFIX.length())),
                        SectionSerializer.decodeSection(tag.getByteArray(name), this.biomes));
            } catch (RuntimeException exception) {
                LOGGER.error("Failed to decode MaxY carver snapshot {} of {}", name, pos, exception);
            }
        }
        return snapshots;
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
