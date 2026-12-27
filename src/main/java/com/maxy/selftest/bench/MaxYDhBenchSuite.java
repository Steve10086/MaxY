package com.maxy.selftest.bench;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;
import com.maxy.section.FarColumns;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.SectionTable;
import com.maxy.section.TakenSections;
import com.maxy.section.generation.FarColumnSampler;
import com.maxy.section.generation.GenerationTimings;
import com.maxy.section.generation.SectionWorldgenEntry;
import com.maxy.section.store.SectionData;
import com.maxy.section.store.SectionStorage;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;

/**
 * Dedicated pure-server Distant Horizons (DH) benchmark &amp; determinism suite for MaxY 1.1.
 *
 * <p>Exercises every DH integration path in MaxY with realistic DH workloads (64x64 data-column LOD nodes,
 * multi-threaded worker pools, saved-section overlays across tall worlds with many Y layers, and sparse chunk
 * wrapper bridges) under {@link ServerBenchProfiler} CPU + memory + allocation profiling and exact FNV-1a
 * output hashing:</p>
 * <ul>
 *   <li>{@code rough_st_d0}: Single-thread 64x64 rough LOD nodes at detailLevel=0 (1 blk/col, 4 nodes)</li>
 *   <li>{@code rough_st_d2}: Single-thread 64x64 rough LOD nodes at detailLevel=2 (4 blk/col, 4 nodes)</li>
 *   <li>{@code rough_st_d4}: Single-thread 64x64 rough LOD nodes at detailLevel=4 (16 blk/col, 4 nodes)</li>
 *   <li>{@code rough_mt_d2}: Multi-thread 64x64 rough LOD nodes at detailLevel=2 (16 nodes across DH worker pool)</li>
 *   <li>{@code saved_hit}: Concurrent {@link ColumnSections#restoreSaved} on populated saved spawn columns (60+ Y layers)</li>
 *   <li>{@code saved_miss}: Concurrent {@link ColumnSections#restoreSaved} on unvisited far columns (60+ Y layers)</li>
 *   <li>{@code chunk_bridge}: {@code DistantHorizonsChunkMixin} bridge ({@link TakenSections}, {@code nonAirRange},
 *       full block sweep, and dropped-section {@code lightSources}) across loaded spawn chunks</li>
 * </ul>
 */
public final class MaxYDhBenchSuite {
    /** Matches Distant Horizons {@code FullDataSourceV2.WIDTH}. */
    private static final int NODE_WIDTH = 64;
    /** Matches Distant Horizons {@code VerticalPages.PAGE_HEIGHT}. */
    private static final int PAGE_HEIGHT = 4096;
    /** Matches {@code DistantHorizonsRoughGeneratorMixin.MAXY_SKIN}. */
    private static final int MAXY_SKIN = 4;

    private static final int SYNTHETIC_LAYER_COUNT = 48;
    private static final int SYNTHETIC_CHUNK_X = 40_000;
    private static final int SYNTHETIC_CHUNK_Z = 40_000;

    private static final long FNV_OFFSET = 0xCBF29CE484222325L;
    private static final long FNV_PRIME = 0x100000001B3L;

    private static final int AIR_BLOCK_ID = BuiltInRegistries.BLOCK.getId(Blocks.AIR);
    private static final int WATER_BLOCK_ID = BuiltInRegistries.BLOCK.getId(Blocks.WATER);
    private static final int ICE_BLOCK_ID = BuiltInRegistries.BLOCK.getId(Blocks.ICE);
    private static final int SNOW_BLOCK_ID = BuiltInRegistries.BLOCK.getId(Blocks.SNOW_BLOCK);
    private static final int GRASS_BLOCK_ID = BuiltInRegistries.BLOCK.getId(Blocks.GRASS_BLOCK);

    private MaxYDhBenchSuite() {
    }

    private record TerrainPoint(int bottom, int top, int blockId, int biomeId, int skyLight, int blockLight) {
    }

    private record RoughNodeMetrics(
            long initNanos,
            long heightsNanos,
            long aroundNanos,
            long columnsNanos,
            long blendNanos,
            long biomesPointsNanos,
            long pagesNanos,
            long segments,
            long points,
            int pages,
            long hash) {
    }

    public static int runSuite(CommandSourceStack source, String label, String selector) {
        ServerLevel level = source.getLevel();
        MinecraftServer server = source.getServer();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MAXYBENCH_DHSUITE no section runtime"));
            return 0;
        }
        String sel = selector == null ? "all" : selector.trim().toLowerCase(Locale.ROOT);
        boolean runAll = sel.isEmpty() || "all".equals(sel);

        // Warmup: 1 untimed d=2 node so VanillaColumnWindows.verify() & hot JIT paths are warm before item #1.
        if (runAll || sel.startsWith("rough")) {
            FarColumnSampler warmSampler = FarColumnSampler.of(level, true);
            if (warmSampler == null) {
                source.sendFailure(Component.literal("MAXYBENCH_DHSUITE FarColumnSampler unavailable"));
                return 0;
            }
            Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
            runSingleRoughNode(level, biomeRegistry, 32, 32, 2);
        }

        int cpus = Math.max(1, Runtime.getRuntime().availableProcessors());
        int mtRoughThreads = Math.min(8, Math.max(2, cpus / 2));
        int mtRestoreThreads = Math.min(4, Math.max(2, cpus / 4));

        int executed = 0;
        if (runAll || "rough_st_d0".equals(sel)) {
            runRoughBench(source, server, level, label + "_rough_st_d0", "rough_st_d0", 0, 2, 2, 64, 64, 1);
            executed++;
        }
        if (runAll || "rough_st_d2".equals(sel)) {
            runRoughBench(source, server, level, label + "_rough_st_d2", "rough_st_d2", 2, 2, 2, 128, 128, 1);
            executed++;
        }
        if (runAll || "rough_st_d4".equals(sel)) {
            runRoughBench(source, server, level, label + "_rough_st_d4", "rough_st_d4", 4, 2, 2, 256, 256, 1);
            executed++;
        }
        if (runAll || "rough_mt_d2".equals(sel)) {
            runRoughBench(source, server, level, label + "_rough_mt_d2", "rough_mt_d2", 2, 4, 8, 512, 512, mtRoughThreads);
            executed++;
        }
        if (runAll || "saved_hit".equals(sel) || "saved_miss".equals(sel)) {
            runSavedRestoreBenches(source, server, level, runtime, label, sel, runAll, mtRestoreThreads);
            executed += runAll ? 2 : 1;
        }
        if (runAll || "chunk_bridge".equals(sel)) {
            runChunkBridgeBench(source, server, level, label + "_chunk_bridge", 6, 25);
            executed++;
        }

        if (executed == 0) {
            source.sendFailure(Component.literal("MAXYBENCH_DHSUITE unknown selector: " + selector));
            return 0;
        }

        String doneLine = String.format(Locale.ROOT,
                "MAXYBENCH_DHSUITE_DONE label=%s selector=%s items=%d height=%d",
                label, sel, executed, level.getHeight());
        MaxYMod.LOGGER.info(doneLine);
        source.sendSuccess(() -> Component.literal(doneLine), false);
        return 1;
    }

    // -------------------------------------------------------------------------
    // Items 1-4: Rough LOD Node Generation (ST d0/d2/d4 and MT d2)
    // -------------------------------------------------------------------------

    private static void runRoughBench(
            CommandSourceStack source,
            MinecraftServer server,
            ServerLevel level,
            String sessionLabel,
            String suiteItem,
            int detailLevel,
            int nodesX,
            int nodesZ,
            int baseChunkX,
            int baseChunkZ,
            int threads) {
        int nodeCount = nodesX * nodesZ;
        int step = 1 << detailLevel;
        int nodeChunks = (NODE_WIDTH * step) >> 4;
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);

        ExecutorService pool = null;
        if (threads > 1) {
            AtomicInteger tid = new AtomicInteger();
            pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "DH-Worker-" + tid.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            warmPool(pool, threads);
        }

        try {
            GenerationTimings.reset();
            ServerBenchProfiler.begin(server, level, sessionLabel);
            long startNanos = System.nanoTime();

            RoughNodeMetrics[] results = new RoughNodeMetrics[nodeCount];
            if (pool == null) {
                int idx = 0;
                for (int nx = 0; nx < nodesX; nx++) {
                    for (int nz = 0; nz < nodesZ; nz++) {
                        int cx = baseChunkX + nx * nodeChunks;
                        int cz = baseChunkZ + nz * nodeChunks;
                        results[idx++] = runSingleRoughNode(level, biomeRegistry, cx, cz, detailLevel);
                        ServerBenchProfiler.sampleIfDue();
                    }
                }
            } else {
                try {
                    List<Future<RoughNodeMetrics>> futures = new ArrayList<>(nodeCount);
                    for (int nx = 0; nx < nodesX; nx++) {
                        for (int nz = 0; nz < nodesZ; nz++) {
                            final int cx = baseChunkX + nx * nodeChunks;
                            final int cz = baseChunkZ + nz * nodeChunks;
                            futures.add(pool.submit(() -> runSingleRoughNode(level, biomeRegistry, cx, cz, detailLevel)));
                        }
                    }
                    for (int i = 0; i < nodeCount; i++) {
                        results[i] = futures.get(i).get();
                        ServerBenchProfiler.sampleIfDue();
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("DH rough MT benchmark interrupted", exception);
                } catch (ExecutionException exception) {
                    throw new RuntimeException("DH rough MT benchmark failed", exception.getCause());
                }
            }

            long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
            double wallSec = elapsedNanos / 1e9;

            long initNanos = 0L;
            long heightsNanos = 0L;
            long aroundNanos = 0L;
            long columnsNanos = 0L;
            long blendNanos = 0L;
            long biomesPointsNanos = 0L;
            long pagesNanos = 0L;
            long totalSegments = 0L;
            long totalPoints = 0L;
            int totalPages = 0;
            long combinedHash = FNV_OFFSET;

            for (RoughNodeMetrics m : results) {
                initNanos += m.initNanos();
                heightsNanos += m.heightsNanos();
                aroundNanos += m.aroundNanos();
                columnsNanos += m.columnsNanos();
                blendNanos += m.blendNanos();
                biomesPointsNanos += m.biomesPointsNanos();
                pagesNanos += m.pagesNanos();
                totalSegments += m.segments();
                totalPoints += m.points();
                totalPages += m.pages();
                combinedHash = mix(combinedHash, m.hash());
            }

            long totalOutputCols = (long) nodeCount * NODE_WIDTH * NODE_WIDTH;
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("suiteItem", suiteItem);
            extra.put("dimensionHeight", level.getHeight());
            extra.put("paged", level.getHeight() > FarColumnSampler.MAX_HEIGHT);
            extra.put("detailLevel", detailLevel);
            extra.put("threads", threads);
            extra.put("units", nodeCount);
            extra.put("unitName", "nodes");
            extra.put("unitsPerSec", nodeCount / wallSec);
            extra.put("subUnits", totalOutputCols);
            extra.put("subUnitName", "cols");
            extra.put("subUnitsPerSec", totalOutputCols / wallSec);
            extra.put("totalSegments", totalSegments);
            extra.put("totalPoints", totalPoints);
            extra.put("totalPages", totalPages);
            extra.put("stageInitMs", initNanos / 1e6);
            extra.put("stageHeightsMs", heightsNanos / 1e6);
            extra.put("stageAroundMs", aroundNanos / 1e6);
            extra.put("stageColumnsMs", columnsNanos / 1e6);
            extra.put("stageBlendMs", blendNanos / 1e6);
            extra.put("stageBiomesPointsMs", biomesPointsNanos / 1e6);
            extra.put("stagePagesMs", pagesNanos / 1e6);
            extra.put("contentHash", Long.toHexString(combinedHash));
            ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

            String line = String.format(Locale.ROOT,
                    "MAXYBENCH_DHITEM item=%s d=%d thr=%d nodes=%d wallMs=%.1f nodes/s=%.2f cols/s=%.0f "
                            + "stagesMs=[init=%.1f heights=%.1f around=%.1f cols=%.1f blend=%.1f biomes=%.1f pages=%.1f] "
                            + "segs=%d pts=%d pages=%d hash=%s",
                    suiteItem, detailLevel, threads, nodeCount, elapsedNanos / 1e6,
                    nodeCount / wallSec, totalOutputCols / wallSec,
                    initNanos / 1e6, heightsNanos / 1e6, aroundNanos / 1e6, columnsNanos / 1e6,
                    blendNanos / 1e6, biomesPointsNanos / 1e6, pagesNanos / 1e6,
                    totalSegments, totalPoints, totalPages, Long.toHexString(combinedHash));
            MaxYMod.LOGGER.info(line);
            source.sendSuccess(() -> Component.literal(line), false);
            if (summary != null) {
                source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
            }
        } finally {
            if (pool != null) {
                pool.shutdownNow();
            }
        }
    }

    /**
     * Mirrors {@code DistantHorizonsRoughGeneratorMixin#maxy$generate}, {@code maxy$points}, and {@code maxy$page}
     * 1:1 on a full 64x64 DH LOD node using pure server types.
     */
    private static RoughNodeMetrics runSingleRoughNode(
            ServerLevel level, Registry<Biome> biomeRegistry, int chunkPosMinX, int chunkPosMinZ, int detailLevel) {
        long t0 = System.nanoTime();
        FarColumnSampler sampler = FarColumnSampler.of(level, true);
        if (sampler == null) {
            throw new IllegalStateException("FarColumnSampler unavailable for " + level.dimension().location());
        }
        long t1 = System.nanoTime();

        int width = NODE_WIDTH;
        int step = 1 << detailLevel;
        int minY = level.getMinBuildHeight();
        int levelHeight = level.getHeight();
        boolean paged = levelHeight > FarColumnSampler.MAX_HEIGHT;
        int side = width / 2;
        int border = paged ? 1 : 0;
        int wide = side + 2 * border;

        int[][] heights = new int[wide * wide][];
        for (int x = 0; x < wide; x++) {
            for (int z = 0; z < wide; z++) {
                heights[x * wide + z] = sampler.heights(
                        chunkPosMinX * 16 + 2 * (x - border) * step,
                        chunkPosMinZ * 16 + 2 * (z - border) * step);
            }
        }
        long t2 = System.nanoTime();

        int[][] ranges = FarColumns.around(heights, wide);
        long t3 = System.nanoTime();

        List<List<FarColumns.Segment>> sampled = new ArrayList<>(side * side);
        BitSet pages = new BitSet();
        pages.set(0);
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) {
                int[] range = ranges[(x + border) * wide + z + border];
                FarColumnSampler.Column column = sampler.column(
                        chunkPosMinX * 16 + 2 * x * step,
                        chunkPosMinZ * 16 + 2 * z * step,
                        range[0],
                        range[1]);
                sampled.add(column.segments());
                if (paged) {
                    for (int section : column.surface()) {
                        int y = section * 16 - minY;
                        if (y >= 0 && y < levelHeight) {
                            pages.set(y / PAGE_HEIGHT);
                        }
                    }
                }
            }
        }
        long t4 = System.nanoTime();

        List<List<FarColumns.Segment>> blended = new ArrayList<>(width * width);
        long segmentCount = 0L;
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < width; z++) {
                int x0 = x & ~1;
                int z0 = z & ~1;
                int x1 = Math.min(x0 + 2, width - 2);
                int z1 = Math.min(z0 + 2, width - 2);
                double tx = x1 == x0 ? 0.0D : (x - x0) / 2.0D;
                double tz = z1 == z0 ? 0.0D : (z - z0) / 2.0D;
                int row0 = (x0 / 2) * side;
                int row1 = (x1 / 2) * side;
                List<FarColumns.Segment> col = FarColumns.blend(
                        FarColumns.blend(sampled.get(row0 + z0 / 2), sampled.get(row1 + z0 / 2), tx),
                        FarColumns.blend(sampled.get(row0 + z1 / 2), sampled.get(row1 + z1 / 2), tx),
                        tz);
                blended.add(col);
                segmentCount += col.size();
            }
        }
        long t5 = System.nanoTime();

        List<List<TerrainPoint>> columns = new ArrayList<>(width * width);
        long pointCount = 0L;
        for (int x = 0; x < width; x++) {
            int bx = chunkPosMinX * 16 + x * step;
            for (int z = 0; z < width; z++) {
                int bz = chunkPosMinZ * 16 + z * step;
                List<FarColumns.Segment> col = blended.get(x * width + z);
                List<TerrainPoint> points = buildPoints(level, biomeRegistry, sampler, col, bx, bz, minY);
                columns.add(points);
                pointCount += points.size();
            }
        }
        long t6 = System.nanoTime();

        int pageCount = 0;
        long nodeHash = FNV_OFFSET;
        for (int page = pages.nextSetBit(0); page >= 0; page = pages.nextSetBit(page + 1)) {
            pageCount++;
            int base = page * PAGE_HEIGHT;
            nodeHash = mix(nodeHash, page);
            for (int x = 0; x < width; x++) {
                for (int z = 0; z < width; z++) {
                    List<TerrainPoint> points = columns.get(x * width + z);
                    List<TerrainPoint> pagedPoints = paged ? slicePage(points, base) : points;
                    nodeHash = mix(nodeHash, pagedPoints.size());
                    for (int i = 0; i < pagedPoints.size(); i++) {
                        TerrainPoint p = pagedPoints.get(i);
                        nodeHash = mix(nodeHash, p.bottom());
                        nodeHash = mix(nodeHash, p.top());
                        nodeHash = mix(nodeHash, p.blockId());
                        nodeHash = mix(nodeHash, p.biomeId());
                        nodeHash = mix(nodeHash, p.skyLight());
                        nodeHash = mix(nodeHash, p.blockLight());
                    }
                }
            }
        }
        long t7 = System.nanoTime();

        return new RoughNodeMetrics(
                t1 - t0, t2 - t1, t3 - t2, t4 - t3, t5 - t4, t6 - t5, t7 - t6,
                segmentCount, pointCount, pageCount, nodeHash);
    }

    private static List<TerrainPoint> buildPoints(
            ServerLevel level,
            Registry<Biome> biomeRegistry,
            FarColumnSampler sampler,
            List<FarColumns.Segment> column,
            int x,
            int z,
            int minY) {
        List<TerrainPoint> points = new ArrayList<>(column.size() + 1);
        for (int i = 0; i < column.size(); i++) {
            FarColumns.Segment segment = column.get(i);
            FarColumns.Segment above = i + 1 < column.size() ? column.get(i + 1) : null;
            boolean open = above == null || above.kind() == FarColumns.Kind.AIR;
            Holder<Biome> biome = SectionWorldgenEntry.noiseBiome(
                    level, QuartPos.fromBlock(x), QuartPos.fromBlock(segment.top() - 1), QuartPos.fromBlock(z));
            int biomeId = biomeRegistry.getId(biome.value());
            boolean cold = biome.value().getBaseTemperature() < 0.15F;
            int bottom = segment.bottom() - minY;
            int top = segment.top() - minY;
            switch (segment.kind()) {
                case AIR -> points.add(new TerrainPoint(bottom, top, AIR_BLOCK_ID, biomeId, 15, 0));
                case FLUID -> {
                    BlockState state = sampler.fluid(x, segment.bottom(), z);
                    boolean water = state.is(Blocks.WATER);
                    int blockId = water ? WATER_BLOCK_ID : BuiltInRegistries.BLOCK.getId(state.getBlock());
                    int lightEmission = state.getLightEmission();
                    boolean frozen = water && open && cold;
                    if (!frozen || top - bottom > 1) {
                        points.add(new TerrainPoint(bottom, frozen ? top - 1 : top, blockId, biomeId, 15, lightEmission));
                    }
                    if (frozen) {
                        points.add(new TerrainPoint(top - 1, top, ICE_BLOCK_ID, biomeId, 15, 0));
                    }
                }
                case SOLID -> {
                    int surfaceBlockId = open && cold ? SNOW_BLOCK_ID : GRASS_BLOCK_ID;
                    int light = above != null && above.kind() == FarColumns.Kind.FLUID
                            ? Math.max(0, 15 - (above.top() - above.bottom())) : 15;
                    int skin = Math.max(bottom, top - MAXY_SKIN);
                    if (skin > bottom) {
                        int groundId = BuiltInRegistries.BLOCK.getId(sampler.ground().getBlock());
                        points.add(new TerrainPoint(bottom, skin, groundId, biomeId, light, 0));
                    }
                    points.add(new TerrainPoint(skin, top, surfaceBlockId, biomeId, light, 0));
                }
            }
        }
        return points;
    }

    private static List<TerrainPoint> slicePage(List<TerrainPoint> points, int base) {
        List<TerrainPoint> page = new ArrayList<>(4);
        for (int i = 0; i < points.size(); i++) {
            TerrainPoint point = points.get(i);
            int bottom = Math.max(0, point.bottom() - base);
            int top = Math.min(PAGE_HEIGHT, point.top() - base);
            if (top > bottom) {
                page.add(new TerrainPoint(bottom, top, point.blockId(), point.biomeId(), point.skyLight(), point.blockLight()));
            }
        }
        return page;
    }

    // -------------------------------------------------------------------------
    // Items 5 & 6: Saved-Section Restoration (DistantHorizonsChunkGeneratorMixin)
    // -------------------------------------------------------------------------

    private static void runSavedRestoreBenches(
            CommandSourceStack source,
            MinecraftServer server,
            ServerLevel level,
            SectionRuntime runtime,
            String label,
            String selector,
            boolean runAll,
            int threads) {
        SectionStorage storage = runtime.getStorage();
        if (storage == null) {
            source.sendFailure(Component.literal("MAXYBENCH_DHSUITE SectionStorage unavailable"));
            return;
        }
        Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        BlockPos spawn = level.getSharedSpawnPos();
        int spawnCx = spawn.getX() >> 4;
        int spawnCz = spawn.getZ() >> 4;
        int radius = 6; // 13x13 = 169 spawn columns

        // Persist all loaded spawn chunks so disk has real populated sections across the spawn square.
        int persistedSections = 0;
        List<ChunkPos> populatedSpawnCols = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(spawnCx + dx, spawnCz + dz);
                if (chunk != null) {
                    int saved = runtime.saveSectionsForChunk(chunk);
                    persistedSections += saved;
                    if (saved > 0) {
                        populatedSpawnCols.add(chunk.getPos());
                    }
                }
            }
        }

        // Seed 48 realistic scattered Y-layer directories far away to simulate a vertically explored tall world
        // (60+ known Y layers in SectionStorage), then delete them after benchmarking.
        List<Long> syntheticKeys = new ArrayList<>(SYNTHETIC_LAYER_COUNT);
        int minSec = level.getMinSection() + 2;
        int maxSec = level.getMaxSection() - 2;
        int stride = Math.max(1, (maxSec - minSec) / (SYNTHETIC_LAYER_COUNT + 1));
        for (int i = 0; i < SYNTHETIC_LAYER_COUNT; i++) {
            int sy = minSec + (i + 1) * stride;
            long key = SectionPosKey.asLong(SYNTHETIC_CHUNK_X, sy, SYNTHETIC_CHUNK_Z);
            LevelChunkSection sec = new LevelChunkSection(biomeRegistry);
            sec.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState(), false);
            SectionData data = new SectionData(key, SectionStatus.FULL);
            data.setSection(sec);
            storage.save(key, data);
            syntheticKeys.add(key);
        }
        storage.flush();
        MaxYMod.LOGGER.info("MAXYBENCH_DHSUITE prepared saved storage: persistedSpawnSections={} syntheticLayers={}",
                persistedSections, syntheticKeys.size());

        try {
            if (runAll || "saved_hit".equals(selector)) {
                List<ChunkPos> hitCols = populatedSpawnCols;
                int hitPasses = Math.max(10, Math.min(120, 2000 / Math.max(1, hitCols.size())));
                runSavedRestoreSingle(
                        source, server, level, storage, biomeRegistry,
                        label + "_saved_hit", "saved_hit", hitCols, hitPasses, threads);
            }
            if (runAll || "saved_miss".equals(selector)) {
                // 64 distinct region coordinates (stride 32 chunks = 1 region) x 64 passes = 4096 unvisited column restores
                List<ChunkPos> missCols = new ArrayList<>(64);
                for (int rx = 0; rx < 8; rx++) {
                    for (int rz = 0; rz < 8; rz++) {
                        missCols.add(new ChunkPos(1024 + rx * 32 + (rx & 7), 1024 + rz * 32 + (rz & 7)));
                    }
                }
                runSavedRestoreSingle(
                        source, server, level, storage, biomeRegistry,
                        label + "_saved_miss", "saved_miss", missCols, 64, threads);
            }
        } finally {
            for (long key : syntheticKeys) {
                storage.delete(key);
            }
            storage.flush();
        }
    }

    private record RestoreColResult(int sectionsRestored, long hash) {
    }

    private static void runSavedRestoreSingle(
            CommandSourceStack source,
            MinecraftServer server,
            ServerLevel level,
            SectionStorage storage,
            Registry<Biome> biomeRegistry,
            String sessionLabel,
            String suiteItem,
            List<ChunkPos> columns,
            int passes,
            int threads) {
        int totalOps = columns.size() * passes;
        AtomicInteger tid = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "DH-Worker-Restore-" + tid.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        warmPool(pool, threads);

        try {
            GenerationTimings.reset();
            ServerBenchProfiler.begin(server, level, sessionLabel);
            long startNanos = System.nanoTime();

            RestoreColResult[] results = new RestoreColResult[totalOps];
            try {
                List<Future<RestoreColResult>> futures = new ArrayList<>(totalOps);
                for (int p = 0; p < passes; p++) {
                    for (int i = 0; i < columns.size(); i++) {
                        final ChunkPos pos = columns.get(i);
                        Callable<RestoreColResult> task = () -> {
                            ProtoChunk proto = new ProtoChunk(pos, UpgradeData.EMPTY, level, biomeRegistry, null);
                            ColumnSections.restoreSaved(proto, storage);
                            SectionTable table = ColumnSections.table(proto);
                            if (table == null) {
                                return new RestoreColResult(0, FNV_OFFSET);
                            }
                            int[] ys = table.ys();
                            long h = mix(FNV_OFFSET, ys.length);
                            for (int sy : ys) {
                                h = mix(h, sy);
                                LevelChunkSection sec = table.get(sy);
                                if (sec != null && !sec.hasOnlyAir()) {
                                    // Hash 64 strided sample points per restored section (fast, deterministic, sensitive to any block shift)
                                    for (int by = 0; by < 16; by += 4) {
                                        for (int bz = 0; bz < 16; bz += 4) {
                                            for (int bx = 0; bx < 16; bx += 4) {
                                                h = mix(h, BuiltInRegistries.BLOCK.getId(sec.getBlockState(bx, by, bz).getBlock()));
                                            }
                                        }
                                    }
                                }
                            }
                            return new RestoreColResult(ys.length, h);
                        };
                        futures.add(pool.submit(task));
                    }
                }
                for (int i = 0; i < totalOps; i++) {
                    results[i] = futures.get(i).get();
                    if ((i & 31) == 31) {
                        ServerBenchProfiler.sampleIfDue();
                    }
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("DH saved restore benchmark interrupted", exception);
            } catch (ExecutionException exception) {
                throw new RuntimeException("DH saved restore benchmark failed", exception.getCause());
            }

            long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
            double wallSec = elapsedNanos / 1e9;
            long totalSections = 0L;
            long combinedHash = FNV_OFFSET;
            for (RestoreColResult r : results) {
                totalSections += r.sectionsRestored();
                combinedHash = mix(combinedHash, r.hash());
            }

            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("suiteItem", suiteItem);
            extra.put("dimensionHeight", level.getHeight());
            extra.put("paged", level.getHeight() > FarColumnSampler.MAX_HEIGHT);
            extra.put("threads", threads);
            extra.put("units", totalOps);
            extra.put("unitName", "cols");
            extra.put("unitsPerSec", totalOps / wallSec);
            extra.put("subUnits", totalSections);
            extra.put("subUnitName", "sections");
            extra.put("subUnitsPerSec", totalSections / wallSec);
            extra.put("passes", passes);
            extra.put("uniqueColumns", columns.size());
            extra.put("contentHash", Long.toHexString(combinedHash));
            ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

            String line = String.format(Locale.ROOT,
                    "MAXYBENCH_DHITEM item=%s thr=%d cols=%d sections=%d wallMs=%.1f cols/s=%.1f secs/s=%.1f hash=%s",
                    suiteItem, threads, totalOps, totalSections, elapsedNanos / 1e6,
                    totalOps / wallSec, totalSections / wallSec, Long.toHexString(combinedHash));
            MaxYMod.LOGGER.info(line);
            source.sendSuccess(() -> Component.literal(line), false);
            if (summary != null) {
                source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // -------------------------------------------------------------------------
    // Item 7: Sparse Chunk Wrapper Bridge (DistantHorizonsChunkMixin)
    // -------------------------------------------------------------------------

    private static void runChunkBridgeBench(
            CommandSourceStack source,
            MinecraftServer server,
            ServerLevel level,
            String sessionLabel,
            int radius,
            int passes) {
        BlockPos spawn = level.getSharedSpawnPos();
        int spawnCx = spawn.getX() >> 4;
        int spawnCz = spawn.getZ() >> 4;

        List<LevelChunk> chunks = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(spawnCx + dx, spawnCz + dz);
                if (chunk != null && ColumnSections.table(chunk) != null) {
                    chunks.add(chunk);
                }
            }
        }
        if (chunks.isEmpty()) {
            source.sendFailure(Component.literal("MAXYBENCH_DHSUITE no loaded sparse chunks for chunk_bridge"));
            return;
        }

        GenerationTimings.reset();
        ServerBenchProfiler.begin(server, level, sessionLabel);
        long startNanos = System.nanoTime();

        long totalBlocksRead = 0L;
        long totalLiveLights = 0L;
        long totalDroppedLights = 0L;
        long totalSectionsVisited = 0L;
        long combinedHash = FNV_OFFSET;
        BlockState air = Blocks.AIR.defaultBlockState();

        for (int pass = 0; pass < passes; pass++) {
            for (int ci = 0; ci < chunks.size(); ci++) {
                LevelChunk chunk = chunks.get(ci);
                SectionTable liveTable = ColumnSections.table(chunk);
                if (liveTable == null) {
                    continue;
                }

                // 1. TakenSections snapshot (ChunkWrapper.<init>)
                TakenSections taken = new TakenSections(liveTable);

                // 2. getMinNonEmptyHeight / getMaxNonEmptyHeight / getKnownSectionYs (exact mixin sequence)
                SectionTable allForMin = taken.all();
                int[] ysForMin = allForMin.ys();
                int nonAirMin = ColumnSections.nonAirRange(chunk, allForMin)[0];
                int minHeight = ysForMin.length == 0 ? nonAirMin : Math.min(nonAirMin, ysForMin[0] * 16);
                int maxHeight = ColumnSections.nonAirRange(chunk, taken.all())[1];
                int[] knownYs = taken.all().ys();
                totalSectionsVisited += knownYs.length;

                // 3. Full [minHeight, maxHeight) block read sweep via taken.get(y >> 4) (ChunkWrapper.getBlockState)
                long chunkBlockHash = mix(FNV_OFFSET, minHeight);
                chunkBlockHash = mix(chunkBlockHash, maxHeight);
                chunkBlockHash = mix(chunkBlockHash, knownYs.length);
                for (int y = minHeight; y < maxHeight; y++) {
                    int sy = y >> 4;
                    int ly = y & 15;
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            LevelChunkSection sec = taken.get(sy);
                            BlockState state = sec == null ? air : sec.getBlockState(x, ly, z);
                            chunkBlockHash = mix(chunkBlockHash, BuiltInRegistries.BLOCK.getId(state.getBlock()));
                            totalBlocksRead++;
                        }
                    }
                }

                // 4. Light source extraction: live findBlockLightSources + dropped-section TakenSections.forEachDropped
                long[] lightAcc = {0L, 0L, FNV_OFFSET};
                chunk.findBlockLightSources((pos, state) -> {
                    lightAcc[0]++;
                    lightAcc[2] = mix(lightAcc[2], pos.asLong());
                });
                // Simulate an unloaded chunk whose sections were all dropped after ChunkWrapper took it.
                SectionTable emptyLive = new SectionTable();
                emptyLive.putAll(liveTable);
                TakenSections droppedSnapshot = new TakenSections(emptyLive);
                for (int sy : knownYs) {
                    emptyLive.remove(sy);
                }
                droppedSnapshot.forEachDropped((sy, sec) -> ColumnSections.lightSources(chunk, sy, sec, (pos, state) -> {
                    lightAcc[1]++;
                    lightAcc[2] = mix(lightAcc[2], pos.asLong());
                }));

                totalLiveLights += lightAcc[0];
                totalDroppedLights += lightAcc[1];
                combinedHash = mix(combinedHash, chunkBlockHash);
                combinedHash = mix(combinedHash, lightAcc[0]);
                combinedHash = mix(combinedHash, lightAcc[1]);
                combinedHash = mix(combinedHash, lightAcc[2]);

                if ((ci & 15) == 15) {
                    ServerBenchProfiler.sampleIfDue();
                }
            }
        }

        long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
        double wallSec = elapsedNanos / 1e9;
        int totalChunks = chunks.size() * passes;
        double mBlocks = totalBlocksRead / 1_000_000.0D;

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("suiteItem", "chunk_bridge");
        extra.put("dimensionHeight", level.getHeight());
        extra.put("paged", level.getHeight() > FarColumnSampler.MAX_HEIGHT);
        extra.put("threads", 1);
        extra.put("units", totalChunks);
        extra.put("unitName", "chunks");
        extra.put("unitsPerSec", totalChunks / wallSec);
        extra.put("subUnits", mBlocks);
        extra.put("subUnitName", "Mblocks");
        extra.put("subUnitsPerSec", mBlocks / wallSec);
        extra.put("passes", passes);
        extra.put("uniqueChunks", chunks.size());
        extra.put("sectionsVisited", totalSectionsVisited);
        extra.put("liveLights", totalLiveLights);
        extra.put("droppedLights", totalDroppedLights);
        extra.put("contentHash", Long.toHexString(combinedHash));
        ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

        String line = String.format(Locale.ROOT,
                "MAXYBENCH_DHITEM item=chunk_bridge thr=1 chunks=%d secs=%d wallMs=%.1f chunks/s=%.1f Mblocks/s=%.2f "
                        + "liveLights=%d droppedLights=%d hash=%s",
                totalChunks, totalSectionsVisited, elapsedNanos / 1e6,
                totalChunks / wallSec, mBlocks / wallSec,
                totalLiveLights, totalDroppedLights, Long.toHexString(combinedHash));
        MaxYMod.LOGGER.info(line);
        source.sendSuccess(() -> Component.literal(line), false);
        if (summary != null) {
            source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
        }
    }

    private static void warmPool(ExecutorService pool, int threads) {
        List<Future<?>> warm = new ArrayList<>(threads);
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            warm.add(pool.submit(() -> {
                latch.countDown();
                try {
                    latch.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        for (Future<?> f : warm) {
            try {
                f.get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException ignored) {
            }
        }
    }

    private static long mix(long h, long value) {
        h ^= value;
        h *= FNV_PRIME;
        return h;
    }
}
