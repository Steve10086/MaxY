package com.maxy.section.store;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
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
 * <p>Thread-safe: the server thread reads while an IO thread writes. Open files are shared in one
 * LRU capped like vanilla's {@code RegionFileStorage}, so the number of layers never multiplies
 * the open file handles.</p>
 */
public final class MaxYRegionFiles implements AutoCloseable {
    private static final int MAX_OPEN_FILES = 256;
    private static final int MAX_MISSING = 4096;

    private final RegionStorageInfo info;
    private final Path root;
    private final LinkedHashMap<Path, RegionFile> open = new LinkedHashMap<>(64, 0.75f, true);
    // Region files known not to exist: reads of absent data (sections awaiting generation are
    // looked up often) must not touch the file system. Only this class creates region files.
    // Capped like the open files (least recently used out): one path per region and layer, which a dive through a
    // world's height would otherwise keep for every layer it passed.
    private final Set<Path> missing = java.util.Collections.newSetFromMap(
            new LinkedHashMap<Path, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Path, Boolean> eldest) {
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
    public synchronized CompoundTag read(String layer, int x, int z) throws IOException {
        RegionFile file = this.file(layer, x, z, false);
        if (file == null) {
            return null;
        }
        try (DataInputStream input = file.getChunkDataInputStream(new ChunkPos(x, z))) {
            return input == null ? null : NbtIo.read(input);
        }
    }

    /** Writes {@code tag}, or clears the slot when it is null. */
    public synchronized void write(String layer, int x, int z, @Nullable CompoundTag tag) throws IOException {
        RegionFile file = this.file(layer, x, z, tag != null);
        if (file == null) {
            return;
        }
        ChunkPos pos = new ChunkPos(x, z);
        if (tag == null) {
            file.clear(pos);
            return;
        }
        try (DataOutputStream output = file.getChunkDataOutputStream(pos)) {
            NbtIo.write(tag, output);
        }
    }

    public synchronized boolean contains(String layer, int x, int z) throws IOException {
        RegionFile file = this.file(layer, x, z, false);
        return file != null && file.hasChunk(new ChunkPos(x, z));
    }

    public synchronized void flush() throws IOException {
        for (RegionFile file : this.open.values()) {
            file.flush();
        }
    }

    @Override
    public synchronized void close() throws IOException {
        IOException failure = null;
        for (RegionFile file : this.open.values()) {
            try {
                file.close();
            } catch (IOException exception) {
                failure = exception;
            }
        }
        this.open.clear();
        this.missing.clear();
        if (failure != null) {
            throw failure;
        }
    }

    @Nullable
    private RegionFile file(String layer, int x, int z, boolean create) throws IOException {
        Path directory = layer.isEmpty() ? this.root : this.root.resolve(layer);
        Path path = directory.resolve("r." + (x >> 5) + "." + (z >> 5) + ".mca");
        RegionFile file = this.open.get(path);
        if (file != null) {
            return file;
        }
        if (!create && (this.missing.contains(path) || !Files.isRegularFile(path))) {
            this.missing.add(path);
            return null;
        }
        Files.createDirectories(directory);
        if (this.open.size() >= MAX_OPEN_FILES) {
            Iterator<Map.Entry<Path, RegionFile>> eldest = this.open.entrySet().iterator();
            eldest.next().getValue().close();
            eldest.remove();
        }
        file = new RegionFile(this.info, path, directory, false);
        this.open.put(path, file);
        this.missing.remove(path);
        return file;
    }
}
