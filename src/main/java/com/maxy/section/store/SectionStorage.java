package com.maxy.section.store;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.maxy.section.SectionPosKey;
import com.mojang.logging.LogUtils;

import net.minecraft.Util;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * Section persistence in vanilla region files, one folder per section Y
 * ({@code maxy_sections/<dimension>/<sectionY>/r.<x>.<z>.mca}, 32x32 sections per file), see
 * {@link MaxYRegionFiles}. Files only exist for Y levels that hold data, so the per-section cost
 * does not depend on the world height.
 */
public final class SectionStorage implements AutoCloseable {
    public static final String DIRECTORY_NAME = "maxy_sections";
    private static final Logger LOGGER = LogUtils.getLogger();

    private final Path root;
    private final Path dimensionRoot;
    private final ResourceKey<Level> dimension;
    private final Registry<Biome> biomes;
    private final HolderLookup.Provider registries;
    private final MaxYRegionFiles regionFiles;
    /**
     * Writes not yet on disk, newest per section; a null tag is a pending delete. Like vanilla's
     * IOWorker: the caller serializes, a serial mailbox on {@code Util.ioPool()} writes, loads read
     * the pending entry first.
     */
    private final Map<Long, PendingWrite> pending = new ConcurrentHashMap<>();
    /**
     * Section-Y layer directories known to exist on disk or have pending writes. Populated once at
     * startup and updated on writes so absent-layer loads and DH column scans avoid directory listings.
     */
    private final Set<Integer> knownLayers = ConcurrentHashMap.newKeySet();
    /**
     * Per-region ({@code ChunkPos.asLong(rx, rz)}) set of section-Y layers that have a region file on
     * disk or pending writes. Lets {@link #loadColumn} / {@link #loadColumnSections} skip absent regions
     * in O(1) without touching the reader pool or probing unrelated Y layers.
     */
    private final Map<Long, Set<Integer>> regionLayers = new ConcurrentHashMap<>();
    private final Map<Integer, String> layerNames = new ConcurrentHashMap<>();
    private final ProcessorMailbox<Runnable> io;
    /** Reads and parses sections for {@link #loadAsync}, off the server thread. */
    private final ExecutorService readers;
    private static final AtomicInteger READER_THREADS = new AtomicInteger();

    /** Set at level close: a late reader on another thread must not reopen the region files. */
    private volatile boolean closed;

    private record PendingWrite(@Nullable CompoundTag tag) {
    }

    public SectionStorage(
            Path worldRoot,
            ResourceKey<Level> dimension,
            Registry<Biome> biomes,
            HolderLookup.Provider registries) {
        this.root = storageRoot(Objects.requireNonNull(worldRoot, "worldRoot"));
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.biomes = Objects.requireNonNull(biomes, "biomes");
        this.registries = registries;
        this.dimensionRoot = dimensionRoot(this.root, dimension);
        this.regionFiles = new MaxYRegionFiles(
                new RegionStorageInfo(String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                this.dimensionRoot);
        this.scanExistingLayers();
        this.io = ProcessorMailbox.create(Util.ioPool(), "maxy-section-io-" + dimension.location());
        int readerThreads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 3));
        this.readers = Executors.newFixedThreadPool(readerThreads, task -> {
            Thread thread = new Thread(task, "MaxY-SectionRead-" + READER_THREADS.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    private void scanExistingLayers() {
        if (!Files.isDirectory(this.dimensionRoot)) {
            return;
        }
        try (DirectoryStream<Path> layers = Files.newDirectoryStream(this.dimensionRoot)) {
            for (Path layer : layers) {
                try {
                    int sectionY = Integer.parseInt(layer.getFileName().toString());
                    this.knownLayers.add(sectionY);
                    this.layerNames.put(sectionY, Integer.toString(sectionY));
                    this.scanLayerRegions(layer, sectionY);
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (IOException exception) {
            LOGGER.error("Failed to list MaxY section layers", exception);
        }
    }

    private void scanLayerRegions(Path layerDir, int sectionY) {
        if (!Files.isDirectory(layerDir)) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(layerDir, "r.*.*.mca")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                // Format: r.<rx>.<rz>.mca
                int dot1 = name.indexOf('.', 2);
                int dot2 = dot1 > 0 ? name.indexOf('.', dot1 + 1) : -1;
                if (dot1 > 2 && dot2 > dot1 + 1) {
                    try {
                        int rx = Integer.parseInt(name.substring(2, dot1));
                        int rz = Integer.parseInt(name.substring(dot1 + 1, dot2));
                        this.recordRegionLayer(rx, rz, sectionY);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (IOException exception) {
            LOGGER.warn("Failed to list region files in MaxY layer {}", layerDir, exception);
        }
    }

    private void recordRegionLayer(int rx, int rz, int sectionY) {
        long regionKey = net.minecraft.world.level.ChunkPos.asLong(rx, rz);
        this.regionLayers.computeIfAbsent(regionKey, ignored -> ConcurrentHashMap.newKeySet()).add(sectionY);
    }

    private String layerName(int sectionY) {
        return this.layerNames.computeIfAbsent(sectionY, y -> Integer.toString(y));
    }

    public SectionStorage(Path worldRoot, ResourceKey<Level> dimension, Registry<Biome> biomes) {
        this(worldRoot, dimension, biomes, null);
    }

    public SectionStorage(Path worldRoot, ResourceKey<Level> dimension, RegistryAccess registries) {
        this(
                worldRoot,
                dimension,
                registries.registryOrThrow(Registries.BIOME),
                registries);
    }

    public static Path storageRoot(Path worldRoot) {
        return Objects.requireNonNull(worldRoot, "worldRoot").resolve(DIRECTORY_NAME);
    }

    public Path getRoot() {
        return this.root;
    }

    public Path getDimensionRoot() {
        return this.dimensionRoot;
    }

    public ResourceKey<Level> getDimension() {
        return this.dimension;
    }

    public Registry<Biome> getBiomes() {
        return this.biomes;
    }

    public Optional<SectionData> load(long sectionPos) {
        PendingWrite write = this.pending.get(sectionPos);
        CompoundTag tag;
        if (write != null) {
            tag = write.tag();
        } else {
            int sectionY = SectionPosKey.y(sectionPos);
            if (!this.knownLayers.contains(sectionY)) {
                return Optional.empty();
            }
            try {
                tag = this.regionFiles.read(this.layerName(sectionY), SectionPosKey.x(sectionPos), SectionPosKey.z(sectionPos));
            } catch (IOException exception) {
                LOGGER.error("Failed to read MaxY section {}", formatPos(sectionPos), exception);
                return Optional.empty();
            }
        }
        if (tag == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(SectionSerializer.load(sectionPos, tag, this.biomes, this.registries));
        } catch (Exception exception) {
            LOGGER.error("Failed to load MaxY section {}", formatPos(sectionPos), exception);
            return Optional.empty();
        }
    }

    /** Fast O(1) check for whether {@code sectionPos} could possibly have stored or pending data. */
    public boolean mayHaveSection(long sectionPos) {
        return this.knownLayers.contains(SectionPosKey.y(sectionPos))
                || this.pending.containsKey(sectionPos);
    }

    /**
     * {@link #load} on a reader thread: the region file read and the parse stay off the server
     * thread. Requests run in the order they are made (nearest first, when the caller orders them).
     */
    public CompletableFuture<Optional<SectionData>> loadAsync(long sectionPos) {
        return CompletableFuture.supplyAsync(() -> this.closed ? Optional.<SectionData>empty() : this.load(sectionPos), this.readers);
    }

    /**
     * The saved sections of a column with {@code minSectionY <= y < endSectionY}, for readers of the world outside the
     * runtime (a far view). Reads the files: not for the server thread. Writes still queued under a new Y are missed.
     */
    public List<SectionData> loadColumn(int chunkX, int chunkZ, int minSectionY, int endSectionY) {
        if (this.closed) {
            return List.of();
        }
        Set<Integer> layers = this.regionLayers.get(net.minecraft.world.level.ChunkPos.asLong(chunkX >> 5, chunkZ >> 5));
        if (layers == null || layers.isEmpty()) {
            return List.of();
        }
        // On a reader thread: an interrupt of the caller (Distant Horizons cancels its generation threads that way)
        // would close the region files' channels under every other reader and writer. join() is not interruptible.
        try {
            return CompletableFuture.supplyAsync(
                    () -> this.loadColumnHere(chunkX, chunkZ, minSectionY, endSectionY, layers), this.readers).join();
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            return List.of(); // closed meanwhile
        }
    }

    private List<SectionData> loadColumnHere(
            int chunkX, int chunkZ, int minSectionY, int endSectionY, Set<Integer> layers) {
        if (this.closed || layers.isEmpty()) {
            return List.of();
        }
        List<SectionData> sections = new ArrayList<>();
        for (int sectionY : layers) {
            if (sectionY >= minSectionY && sectionY < endSectionY) {
                this.load(SectionPosKey.asLong(chunkX, sectionY, chunkZ)).ifPresent(sections::add);
            }
        }
        return sections;
    }

    /**
     * Fast path for restoring saved {@code FULL} sections into a far-view chunk ({@code ColumnSections.restoreSaved}):
     * skips absent regions without hopping threads, probes only Y layers present in the target region, and decodes
     * only the block/biome {@link net.minecraft.world.level.chunk.LevelChunkSection} payload (skipping entities,
     * ticks, light arrays, and attachments).
     */
    public record RestoredSection(int sectionY, net.minecraft.world.level.chunk.LevelChunkSection section) {
    }

    public List<RestoredSection> loadColumnSections(int chunkX, int chunkZ, int minSectionY, int endSectionY) {
        if (this.closed) {
            return List.of();
        }
        Set<Integer> layers = this.regionLayers.get(net.minecraft.world.level.ChunkPos.asLong(chunkX >> 5, chunkZ >> 5));
        if (layers == null || layers.isEmpty()) {
            return List.of();
        }
        try {
            return CompletableFuture.supplyAsync(
                    () -> this.loadColumnSectionsHere(chunkX, chunkZ, minSectionY, endSectionY, layers), this.readers).join();
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            return List.of();
        }
    }

    private List<RestoredSection> loadColumnSectionsHere(
            int chunkX, int chunkZ, int minSectionY, int endSectionY, Set<Integer> layers) {
        if (this.closed || layers.isEmpty()) {
            return List.of();
        }
        List<RestoredSection> sections = new ArrayList<>();
        for (int sectionY : layers) {
            if (sectionY < minSectionY || sectionY >= endSectionY) {
                continue;
            }
            long sectionPos = SectionPosKey.asLong(chunkX, sectionY, chunkZ);
            PendingWrite write = this.pending.get(sectionPos);
            CompoundTag tag;
            if (write != null) {
                tag = write.tag();
            } else {
                try {
                    tag = this.regionFiles.read(this.layerName(sectionY), chunkX, chunkZ);
                } catch (IOException exception) {
                    LOGGER.error("Failed to read MaxY section {}", formatPos(sectionPos), exception);
                    continue;
                }
            }
            if (tag == null) {
                continue;
            }
            try {
                net.minecraft.world.level.chunk.LevelChunkSection decoded =
                        SectionSerializer.loadFullSectionOnly(tag, this.biomes);
                if (decoded != null) {
                    sections.add(new RestoredSection(sectionY, decoded));
                }
            } catch (Exception exception) {
                LOGGER.error("Failed to decode MaxY section {}", formatPos(sectionPos), exception);
            }
        }
        return sections;
    }

    public boolean save(long sectionPos, SectionData data) {
        Objects.requireNonNull(data, "data");
        if (data.getPos() != sectionPos) {
            LOGGER.error(
                    "Refusing to save MaxY section data for {} into {}",
                    formatPos(data.getPos()),
                    formatPos(sectionPos));
            return false;
        }

        CompoundTag tag;
        try {
            // Serialized here, on the caller's thread: the section keeps changing after this.
            tag = SectionSerializer.save(data, this.registries);
        } catch (Exception exception) {
            LOGGER.error("Failed to serialize MaxY section {}", formatPos(sectionPos), exception);
            return false;
        }
        this.enqueue(sectionPos, new PendingWrite(tag));
        return true;
    }

    public boolean delete(long sectionPos) {
        this.enqueue(sectionPos, new PendingWrite(null));
        return true;
    }

    /**
     * Waits until every queued write is on disk, retrying failed ones once. Returns false when a
     * write still failed; its data stays pending (and readable) so nothing is lost while running.
     */
    public boolean flush() {
        return this.flush(FLUSH_WAIT_SECONDS);
    }

    /** Server-thread callers (saves) wait this long at most: a stuck IO thread is logged, not waited on forever. */
    private static final long FLUSH_WAIT_SECONDS = 20;

    /** Waits for the queued writes; {@code waitSeconds <= 0} waits without a limit (level close). */
    private boolean flush(long waitSeconds) {
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        this.io.tell(() -> {
            for (Long sectionPos : java.util.List.copyOf(this.pending.keySet())) {
                this.writePending(sectionPos);
            }
            try {
                this.regionFiles.flush();
            } catch (IOException exception) {
                LOGGER.error("Failed to flush MaxY section region files", exception);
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
            // The writes stay queued and the IO thread still runs them; the caller reports the save as not flushed.
            LOGGER.error("MaxY: section writes did not finish within {} s ({} pending)", waitSeconds, this.pending.size());
            return false;
        } catch (InterruptedException | java.util.concurrent.ExecutionException failure) {
            Thread.currentThread().interrupt();
            LOGGER.error("MaxY: waiting for section writes failed", failure);
            return false;
        }
        return this.pending.isEmpty();
    }

    /** Flushes, then closes the region files (level unload). */
    @Override
    public void close() {
        this.closed = true;
        // Not shutdownNow(): interrupting a read closes the region files' channels and the writes below would fail.
        // Queued reads see closed and return at once; one in progress finishes.
        this.readers.shutdown();
        try {
            if (!this.readers.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)) {
                LOGGER.warn("MaxY section reads still running at close");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        this.flush(0);
        try {
            this.regionFiles.close();
        } catch (IOException exception) {
            LOGGER.error("Failed to close MaxY section region files", exception);
        }
    }

    /** Tests: stores a raw (for example malformed) section tag. */
    public void putRawForTest(long sectionPos, CompoundTag tag) {
        this.enqueue(sectionPos, new PendingWrite(tag));
    }

    public int pendingWriteCount() {
        return this.pending.size();
    }

    /** Whether the section is written to its region file (pending writes excluded). */
    public boolean isOnDisk(long sectionPos) {
        int sectionY = SectionPosKey.y(sectionPos);
        if (!this.knownLayers.contains(sectionY)) {
            return false;
        }
        try {
            return this.regionFiles.contains(
                    Integer.toString(sectionY), SectionPosKey.x(sectionPos), SectionPosKey.z(sectionPos));
        } catch (IOException exception) {
            return false;
        }
    }

    private void enqueue(long sectionPos, PendingWrite write) {
        if (write.tag() != null) {
            int sectionY = SectionPosKey.y(sectionPos);
            this.knownLayers.add(sectionY);
            this.recordRegionLayer(SectionPosKey.x(sectionPos) >> 5, SectionPosKey.z(sectionPos) >> 5, sectionY);
        }
        this.pending.put(sectionPos, write);
        this.io.tell(() -> this.writePending(sectionPos));
    }

    /** IO thread. Writes the newest pending entry; a newer one queued meanwhile has its own task. */
    private void writePending(long sectionPos) {
        PendingWrite write = this.pending.get(sectionPos);
        if (write == null) {
            return;
        }
        try {
            this.regionFiles.write(
                    layer(sectionPos), SectionPosKey.x(sectionPos), SectionPosKey.z(sectionPos), write.tag());
            this.pending.remove(sectionPos, write);
        } catch (Exception exception) {
            LOGGER.error("Failed to write MaxY section {}", formatPos(sectionPos), exception);
        }
    }

    private static String layer(long sectionPos) {
        return Integer.toString(SectionPosKey.y(sectionPos));
    }

    /** {@code root/<namespace>/<path segments>}, sanitized. Shared with the column metadata store. */
    public static Path dimensionRoot(Path root, ResourceKey<Level> dimension) {
        Path path = root.resolve(sanitizeSegment(dimension.location().getNamespace()));
        for (String segment : dimension.location().getPath().split("/")) {
            if (!segment.isEmpty()) {
                path = path.resolve(sanitizeSegment(segment));
            }
        }

        return path;
    }

    private static String sanitizeSegment(String segment) {
        if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            return "_";
        }

        StringBuilder result = new StringBuilder(segment.length());
        for (int index = 0; index < segment.length(); index++) {
            char character = segment.charAt(index);
            if ((character >= 'a' && character <= 'z')
                    || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9')
                    || character == '_'
                    || character == '-'
                    || character == '.') {
                result.append(character);
            } else {
                result.append('_');
            }
        }

        return result.toString();
    }

    private static String formatPos(long sectionPos) {
        return "(" + SectionPosKey.x(sectionPos)
                + ", " + SectionPosKey.y(sectionPos)
                + ", " + SectionPosKey.z(sectionPos) + ")";
    }
}
