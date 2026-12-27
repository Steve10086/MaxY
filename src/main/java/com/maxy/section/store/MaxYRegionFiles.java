package com.maxy.section.store;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * MaxY data in vanilla region files ({@link RegionFile}: 32x32 slots per file, sector allocation,
 * compression), one folder per layer (a section Y, or none for 2D column data). Files are named
 * like vanilla's ({@code r.<x>.<z>.mca}). One file per section or column cost ~4.7 ms of file
 * system work per write on Windows and millions of files over time; a region write is a sector
 * write into an open file.
 *
 * <p>Thread-safe with per-file concurrency: {@code tableLock} guards only the open/missing LRU maps
 * and slot ref-counts, while each {@link RegionFile} synchronizes only around channel I/O and
 * decompression/NBT parsing runs concurrently across reader threads. Open files are shared in one
 * LRU capped like vanilla's {@code RegionFileStorage}, so the number of layers never multiplies
 * the open file handles.</p>
 */
public final class MaxYRegionFiles implements AutoCloseable {
    private static final int MAX_OPEN_FILES = 256;
    private static final int MAX_MISSING = 4096;

    private record RegionKey(String layer, int rx, int rz) {
    }

    private static final class FileSlot {
        final RegionFile file;
        int activeUsers;
        boolean closeWhenIdle;
        boolean closed;

        FileSlot(RegionFile file) {
            this.file = file;
        }
    }

    private final RegionStorageInfo info;
    private final Path root;
    private final Object tableLock = new Object();
    private final LinkedHashMap<RegionKey, FileSlot> open = new LinkedHashMap<>(64, 0.75f, true);
    // Region files known not to exist: reads of absent data (sections awaiting generation are
    // looked up often) must not touch the file system. Only this class creates region files.
    // Capped like the open files (least recently used out): one key per region and layer, which a dive through a
    // world's height would otherwise keep for every layer it passed.
    private final Set<RegionKey> missing = java.util.Collections.newSetFromMap(
            new LinkedHashMap<RegionKey, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<RegionKey, Boolean> eldest) {
                    return this.size() > MAX_MISSING;
                }
            });

    public MaxYRegionFiles(RegionStorageInfo info, Path root) {
        this.info = info;
        this.root = root;
    }

    public Path root() {
        return this.root;
    }

    @Nullable
    public CompoundTag read(String layer, int x, int z) throws IOException {
        FileSlot slot = this.acquire(layer, x, z, false);
        if (slot == null) {
            return null;
        }
        DataInputStream input;
        try {
            synchronized (slot) {
                input = slot.file.getChunkDataInputStream(new ChunkPos(x, z));
            }
        } finally {
            this.release(slot);
        }
        if (input == null) {
            return null;
        }
        // Decompression and NBT decoding run outside both tableLock and the per-file lock.
        try (DataInputStream in = input) {
            return NbtIo.read(in);
        }
    }

    /** Writes {@code tag}, or clears the slot when it is null. */
    public void write(String layer, int x, int z, @Nullable CompoundTag tag) throws IOException {
        FileSlot slot = this.acquire(layer, x, z, tag != null);
        if (slot == null) {
            return;
        }
        try {
            ChunkPos pos = new ChunkPos(x, z);
            synchronized (slot) {
                if (tag == null) {
                    slot.file.clear(pos);
                    return;
                }
                try (DataOutputStream output = slot.file.getChunkDataOutputStream(pos)) {
                    NbtIo.write(tag, output);
                }
            }
        } finally {
            this.release(slot);
        }
    }

    public boolean contains(String layer, int x, int z) throws IOException {
        FileSlot slot = this.acquire(layer, x, z, false);
        if (slot == null) {
            return false;
        }
        try {
            synchronized (slot) {
                return slot.file.hasChunk(new ChunkPos(x, z));
            }
        } finally {
            this.release(slot);
        }
    }

    public void flush() throws IOException {
        List<FileSlot> snapshot;
        synchronized (this.tableLock) {
            snapshot = new ArrayList<>(this.open.values());
            for (FileSlot slot : snapshot) {
                slot.activeUsers++;
            }
        }
        IOException failure = null;
        for (FileSlot slot : snapshot) {
            try {
                synchronized (slot) {
                    slot.file.flush();
                }
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                }
            } finally {
                this.releaseQuietly(slot);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        List<FileSlot> toCloseNow = new ArrayList<>();
        synchronized (this.tableLock) {
            for (FileSlot slot : this.open.values()) {
                slot.closeWhenIdle = true;
                if (slot.activeUsers == 0 && !slot.closed) {
                    slot.closed = true;
                    toCloseNow.add(slot);
                }
            }
            this.open.clear();
            this.missing.clear();
        }
        IOException failure = null;
        for (FileSlot slot : toCloseNow) {
            try {
                synchronized (slot) {
                    slot.file.close();
                }
            } catch (IOException exception) {
                failure = exception;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Nullable
    private FileSlot acquire(String layer, int x, int z, boolean create) throws IOException {
        RegionKey key = new RegionKey(layer, x >> 5, z >> 5);
        FileSlot evictedToClose = null;
        FileSlot result;
        synchronized (this.tableLock) {
            FileSlot existing = this.open.get(key);
            if (existing != null) {
                existing.activeUsers++;
                return existing;
            }
            if (!create && this.missing.contains(key)) {
                return null;
            }
            Path directory = layer.isEmpty() ? this.root : this.root.resolve(layer);
            Path path = directory.resolve("r." + key.rx + "." + key.rz + ".mca");
            if (!create && !Files.isRegularFile(path)) {
                this.missing.add(key);
                return null;
            }
            Files.createDirectories(directory);
            if (this.open.size() >= MAX_OPEN_FILES) {
                Iterator<Map.Entry<RegionKey, FileSlot>> eldest = this.open.entrySet().iterator();
                FileSlot evicted = eldest.next().getValue();
                eldest.remove();
                evicted.closeWhenIdle = true;
                if (evicted.activeUsers == 0 && !evicted.closed) {
                    evicted.closed = true;
                    evictedToClose = evicted;
                }
            }
            RegionFile file = new RegionFile(this.info, path, directory, false);
            result = new FileSlot(file);
            result.activeUsers = 1;
            this.open.put(key, result);
            this.missing.remove(key);
        }
        if (evictedToClose != null) {
            synchronized (evictedToClose) {
                evictedToClose.file.close();
            }
        }
        return result;
    }

    private void release(FileSlot slot) throws IOException {
        boolean shouldClose;
        synchronized (this.tableLock) {
            slot.activeUsers--;
            shouldClose = slot.closeWhenIdle && slot.activeUsers == 0 && !slot.closed;
            if (shouldClose) {
                slot.closed = true;
            }
        }
        if (shouldClose) {
            synchronized (slot) {
                slot.file.close();
            }
        }
    }

    private void releaseQuietly(FileSlot slot) {
        try {
            this.release(slot);
        } catch (IOException ignored) {
        }
    }
}
