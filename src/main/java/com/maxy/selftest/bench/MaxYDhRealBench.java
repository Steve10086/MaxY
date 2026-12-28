package com.maxy.selftest.bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.GenerationTimings;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.world.ServerLevelWrapper;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhRoughSurfaceGenerator;
import com.seibel.distanthorizons.core.api.internal.SharedApi;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.transformers.LodDataBuilder;
import com.seibel.distanthorizons.core.generation.DhLightingEngine;
import com.seibel.distanthorizons.core.level.IDhServerLevel;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.VerticalPages;
import com.seibel.distanthorizons.core.world.IDhServerWorld;
import com.seibel.distanthorizons.core.wrapperInterfaces.chunk.IChunkWrapper;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Head-to-head real Distant Horizons benchmark comparing Vanilla+DH vs MaxY+DH through the exact
 * live Distant Horizons classes ({@code DhRoughSurfaceGenerator}, {@code FullDataSourceV2},
 * {@code ChunkWrapper}, {@code VerticalPages}).
 *
 * <p>Only touches DH classes inside {@link Impl} after verifying DH is loaded on the classpath,
 * so non-DH server/GameTest runs never trigger {@code NoClassDefFoundError}.</p>
 */
public final class MaxYDhRealBench {
    private MaxYDhRealBench() {
    }

    public static int runSuite(CommandSourceStack source, String label, String selector) {
        try {
            Class.forName("com.seibel.distanthorizons.common.wrappers.worldGeneration.DhRoughSurfaceGenerator");
        } catch (ClassNotFoundException exception) {
            source.sendFailure(Component.literal("MAXYBENCH_DHREAL Distant Horizons mod is not installed"));
            return 0;
        }
        return Impl.runSuite(source, label, selector);
    }

    private static final class Impl {
        private static final int NODE_WIDTH = 64;

        private record NodeAudit(int emptyCols, int nonEmptyCols, int totalPages, long totalPoints) {
        }

        private static int runSuite(CommandSourceStack source, String label, String selector) {
            ServerLevel level = source.getLevel();
            MinecraftServer server = source.getServer();
            boolean maxyManaged = Config.p3Enabled() && SectionRuntime.get(level) != null;
            String modeName = maxyManaged ? "maxy" : "vanilla";

            ServerLevelWrapper levelWrapper = ServerLevelWrapper.getWrapper(level);
            IDhServerWorld dhWorld = SharedApi.tryGetDhServerWorld();
            if (dhWorld == null) {
                source.sendFailure(Component.literal("MAXYBENCH_DHREAL DhServerWorld is not initialized"));
                return 0;
            }
            IDhServerLevel dhLevel = (IDhServerLevel) dhWorld.getOrLoadLevel(levelWrapper);
            if (dhLevel == null) {
                source.sendFailure(Component.literal("MAXYBENCH_DHREAL DhServerLevel unavailable"));
                return 0;
            }

            DhChunkGenerator chunkGen = new DhChunkGenerator(dhLevel);
            DhRoughSurfaceGenerator roughGen = new DhRoughSurfaceGenerator(levelWrapper, chunkGen);
            String sel = selector == null ? "all" : selector.trim().toLowerCase(Locale.ROOT);
            boolean runAll = sel.isEmpty() || "all".equals(sel);

            try {
                // Warmup 1 untimed d=2 node so JIT & DH internal maps are warm.
                if (runAll || sel.startsWith("rough") || "lod_transition".equals(sel)) {
                    generateAndAuditNode(roughGen, (byte) 2, 4, 4);
                }

                int cpus = Math.max(1, Runtime.getRuntime().availableProcessors());
                int mtThreads = Math.min(8, Math.max(2, cpus / 2));

                int executed = 0;
                if (runAll || "rough_st_d0".equals(sel)) {
                    runRoughBench(source, server, level, modeName, roughGen,
                            label + "_rough_st_d0", "rough_st_d0", (byte) 0, 2, 2, 16, 16, 1);
                    executed++;
                }
                if (runAll || "rough_st_d2".equals(sel)) {
                    runRoughBench(source, server, level, modeName, roughGen,
                            label + "_rough_st_d2", "rough_st_d2", (byte) 2, 2, 2, 8, 8, 1);
                    executed++;
                }
                if (runAll || "rough_st_d4".equals(sel)) {
                    runRoughBench(source, server, level, modeName, roughGen,
                            label + "_rough_st_d4", "rough_st_d4", (byte) 4, 2, 2, 4, 4, 1);
                    executed++;
                }
                if (runAll || "rough_mt_d2".equals(sel)) {
                    runRoughBench(source, server, level, modeName, roughGen,
                            label + "_rough_mt_d2", "rough_mt_d2", (byte) 2, 4, 8, 32, 32, mtThreads);
                    executed++;
                }
                if (runAll || "lod_transition".equals(sel)) {
                    runLodTransitionBench(source, server, level, modeName, levelWrapper, roughGen,
                            label + "_lod_transition");
                    executed++;
                }
                if (runAll || "chunk_convert".equals(sel)) {
                    runChunkConvertBench(source, server, level, modeName, levelWrapper,
                            label + "_chunk_convert", 3, 10);
                    executed++;
                }

                if (executed == 0) {
                    source.sendFailure(Component.literal("MAXYBENCH_DHREAL unknown selector: " + selector));
                    return 0;
                }

                String doneLine = String.format(Locale.ROOT,
                        "MAXYBENCH_DHREAL_DONE label=%s mode=%s selector=%s items=%d height=%d paged=%s",
                        label, modeName, sel, executed, level.getHeight(), VerticalPages.isPaged(levelWrapper));
                MaxYMod.LOGGER.info(doneLine);
                source.sendSuccess(() -> Component.literal(doneLine), false);
                return 1;
            } finally {
                chunkGen.close();
            }
        }

        // ---------------------------------------------------------------------
        // Items 1-4: Real DhRoughSurfaceGenerator.generateSurface (ST & MT)
        // ---------------------------------------------------------------------

        private static void runRoughBench(
                CommandSourceStack source,
                MinecraftServer server,
                ServerLevel level,
                String modeName,
                DhRoughSurfaceGenerator roughGen,
                String sessionLabel,
                String suiteItem,
                byte detailLevel,
                int nodesX,
                int nodesZ,
                int basePosX,
                int basePosZ,
                int threads) {
            int nodeCount = nodesX * nodesZ;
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

                NodeAudit[] audits = new NodeAudit[nodeCount];
                long[] nodeLatencyNanos = new long[nodeCount];
                if (pool == null) {
                    int idx = 0;
                    for (int nx = 0; nx < nodesX; nx++) {
                        for (int nz = 0; nz < nodesZ; nz++) {
                            long t0 = System.nanoTime();
                            audits[idx] = generateAndAuditNode(roughGen, detailLevel, basePosX + nx, basePosZ + nz);
                            nodeLatencyNanos[idx] = System.nanoTime() - t0;
                            idx++;
                            ServerBenchProfiler.sampleIfDue();
                        }
                    }
                } else {
                    try {
                        List<Future<Object[]>> futures = new ArrayList<>(nodeCount);
                        for (int nx = 0; nx < nodesX; nx++) {
                            for (int nz = 0; nz < nodesZ; nz++) {
                                final int px = basePosX + nx;
                                final int pz = basePosZ + nz;
                                futures.add(pool.submit(() -> {
                                    long t0 = System.nanoTime();
                                    NodeAudit audit = generateAndAuditNode(roughGen, detailLevel, px, pz);
                                    return new Object[] {audit, System.nanoTime() - t0};
                                }));
                            }
                        }
                        for (int i = 0; i < nodeCount; i++) {
                            Object[] r = futures.get(i).get();
                            audits[i] = (NodeAudit) r[0];
                            nodeLatencyNanos[i] = (Long) r[1];
                            ServerBenchProfiler.sampleIfDue();
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException("DH real rough MT interrupted", exception);
                    } catch (ExecutionException exception) {
                        throw new RuntimeException("DH real rough MT failed", exception.getCause());
                    }
                }

                long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
                double wallSec = elapsedNanos / 1e9;
                Arrays.sort(nodeLatencyNanos);
                double p50Ms = percentileMs(nodeLatencyNanos, 0.50D);
                double p95Ms = percentileMs(nodeLatencyNanos, 0.95D);
                double maxMs = nodeLatencyNanos[nodeLatencyNanos.length - 1] / 1e6;

                long totalEmptyCols = 0L;
                long totalNonEmptyCols = 0L;
                long totalPages = 0L;
                long totalPoints = 0L;
                for (NodeAudit a : audits) {
                    totalEmptyCols += a.emptyCols();
                    totalNonEmptyCols += a.nonEmptyCols();
                    totalPages += a.totalPages();
                    totalPoints += a.totalPoints();
                }

                long totalCols = (long) nodeCount * NODE_WIDTH * NODE_WIDTH;
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("mode", modeName);
                extra.put("suiteItem", suiteItem);
                extra.put("dimensionHeight", level.getHeight());
                extra.put("detailLevel", detailLevel);
                extra.put("threads", threads);
                extra.put("units", nodeCount);
                extra.put("unitName", "nodes");
                extra.put("unitsPerSec", nodeCount / wallSec);
                extra.put("subUnits", totalCols);
                extra.put("subUnitName", "cols");
                extra.put("subUnitsPerSec", totalCols / wallSec);
                extra.put("nodeLatP50Ms", p50Ms);
                extra.put("nodeLatP95Ms", p95Ms);
                extra.put("nodeLatMaxMs", maxMs);
                extra.put("emptyCols", totalEmptyCols);
                extra.put("nonEmptyCols", totalNonEmptyCols);
                extra.put("totalPages", totalPages);
                extra.put("totalPoints", totalPoints);
                ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

                String line = String.format(Locale.ROOT,
                        "MAXYBENCH_DHREAL item=%s mode=%s d=%d thr=%d nodes=%d wallMs=%.1f nodes/s=%.2f cols/s=%.0f "
                                + "nodeMs=[p50=%.1f p95=%.1f max=%.1f] emptyCols=%d/%d pages=%d pts=%d",
                        suiteItem, modeName, detailLevel, threads, nodeCount, elapsedNanos / 1e6,
                        nodeCount / wallSec, totalCols / wallSec, p50Ms, p95Ms, maxMs,
                        totalEmptyCols, totalCols, totalPages, totalPoints);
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

        // ---------------------------------------------------------------------
        // Item 5: Movement LOD Level-Transition Cascade (d4 -> d3 -> d2 -> d1 -> d0)
        // Measures both transition latency (lag-induced holes) and structural gaps
        // (empty columns, downsample holes, parent update holes, vertical page mismatches).
        // ---------------------------------------------------------------------

        private static void runLodTransitionBench(
                CommandSourceStack source,
                MinecraftServer server,
                ServerLevel level,
                String modeName,
                ServerLevelWrapper levelWrapper,
                DhRoughSurfaceGenerator roughGen,
                String sessionLabel) {
            boolean paged = VerticalPages.isPaged(levelWrapper);
            int trajectories = 4; // 4 consecutive d=4 steps along +X (4,096 blocks)
            // Per trajectory: generate parent d=4, then cascade d=3 -> d=2 -> d=1 -> d=0 along child 0/1 (+X)
            int totalCascades = trajectories * 4; // 16 transitions across 4 detail levels
            long[] transitionNanos = new long[totalCascades];
            long[] detailSumNanos = new long[5]; // d=0..4

            long genEmptyCols = 0L;
            long genTotalCols = 0L;
            long downsampleEmptyCols = 0L;
            long downsampleTotalCols = 0L;
            long parentUpdateEmptyCols = 0L;
            long parentUpdateTotalCols = 0L;
            int pageMismatchCount = 0;
            int totalPagePairsChecked = 0;

            GenerationTimings.reset();
            ServerBenchProfiler.begin(server, level, sessionLabel);
            long startNanos = System.nanoTime();

            int tIdx = 0;
            for (int step = 0; step < trajectories; step++) {
                long pos4 = DhSectionPos.encode((byte) (DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + 4), 10 + step, 10);
                long pStart = System.nanoTime();
                FullDataSourceV2 parent = generateNode(roughGen, (byte) 4, pos4);
                detailSumNanos[4] += (System.nanoTime() - pStart);
                NodeAudit a4 = auditDataSource(parent);
                genEmptyCols += a4.emptyCols();
                genTotalCols += NODE_WIDTH * NODE_WIDTH;

                try {
                    long curParentPos = pos4;
                    FullDataSourceV2 curParent = parent;
                    for (int childDetail = 3; childDetail >= 0; childDetail--) {
                        long childPos = DhSectionPos.getChildByIndex(curParentPos, step & 1);
                        long trStart = System.nanoTime();

                        // Step A: Downsample placeholder from parent (d+1 -> d), exactly what DH shows while moving
                        // before the finer child finishes generating.
                        FullDataSourceV2 downsampled = FullDataSourceV2.createEmpty(childPos);
                        try {
                            downsampleAllPages(downsampled, curParent, paged);
                            NodeAudit da = auditDataSource(downsampled);
                            downsampleEmptyCols += da.emptyCols();
                            downsampleTotalCols += NODE_WIDTH * NODE_WIDTH;
                        } finally {
                            closeAllPages(downsampled);
                        }

                        // Step B: Generate actual finer child at detailLevel = childDetail.
                        long gStart = System.nanoTime();
                        FullDataSourceV2 child = generateNode(roughGen, (byte) childDetail, childPos);
                        detailSumNanos[childDetail] += (System.nanoTime() - gStart);
                        NodeAudit ca = auditDataSource(child);
                        genEmptyCols += ca.emptyCols();
                        genTotalCols += NODE_WIDTH * NODE_WIDTH;

                        // Step C: Check page coverage alignment between parent and child on paged worlds.
                        if (paged) {
                            totalPagePairsChecked++;
                            if (!parentCoversChildPages(curParent, child)) {
                                pageMismatchCount++;
                            }
                        }

                        // Step D: Propagate child back into parent via updateFromDataSource (d -> d+1).
                        updateAllPages(curParent, child, paged);
                        NodeAudit pa = auditDataSource(curParent);
                        parentUpdateEmptyCols += pa.emptyCols();
                        parentUpdateTotalCols += NODE_WIDTH * NODE_WIDTH;

                        transitionNanos[tIdx++] = System.nanoTime() - trStart;

                        if (curParent != parent) {
                            closeAllPages(curParent);
                        }
                        curParent = child;
                        curParentPos = childPos;
                        ServerBenchProfiler.sampleIfDue();
                    }
                    if (curParent != parent) {
                        closeAllPages(curParent);
                    }
                } finally {
                    closeAllPages(parent);
                }
            }

            long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
            double wallSec = elapsedNanos / 1e9;
            Arrays.sort(transitionNanos);
            double p50Ms = percentileMs(transitionNanos, 0.50D);
            double p95Ms = percentileMs(transitionNanos, 0.95D);
            double maxMs = transitionNanos[transitionNanos.length - 1] / 1e6;

            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("mode", modeName);
            extra.put("suiteItem", "lod_transition");
            extra.put("dimensionHeight", level.getHeight());
            extra.put("paged", paged);
            extra.put("threads", 1);
            extra.put("units", totalCascades);
            extra.put("unitName", "transitions");
            extra.put("unitsPerSec", totalCascades / wallSec);
            extra.put("subUnits", genTotalCols);
            extra.put("subUnitName", "cols");
            extra.put("subUnitsPerSec", genTotalCols / wallSec);
            extra.put("transLatP50Ms", p50Ms);
            extra.put("transLatP95Ms", p95Ms);
            extra.put("transLatMaxMs", maxMs);
            extra.put("genD4Ms", detailSumNanos[4] / 1e6);
            extra.put("genD3Ms", detailSumNanos[3] / 1e6);
            extra.put("genD2Ms", detailSumNanos[2] / 1e6);
            extra.put("genD1Ms", detailSumNanos[1] / 1e6);
            extra.put("genD0Ms", detailSumNanos[0] / 1e6);
            extra.put("emptyCols", genEmptyCols);
            extra.put("downsampleEmptyCols", downsampleEmptyCols);
            extra.put("downsampleTotalCols", downsampleTotalCols);
            extra.put("parentUpdateEmptyCols", parentUpdateEmptyCols);
            extra.put("pageMismatchCount", pageMismatchCount);
            extra.put("totalPagePairsChecked", totalPagePairsChecked);
            ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

            String line = String.format(Locale.ROOT,
                    "MAXYBENCH_DHREAL item=lod_transition mode=%s paged=%s trans=%d wallMs=%.1f trans/s=%.2f "
                            + "latMs=[p50=%.1f p95=%.1f max=%.1f] dMs=[d4=%.1f d3=%.1f d2=%.1f d1=%.1f d0=%.1f] "
                            + "gaps=[genEmpty=%d/%d downEmpty=%d/%d upEmpty=%d/%d pageMismatch=%d/%d]",
                    modeName, paged, totalCascades, elapsedNanos / 1e6, totalCascades / wallSec,
                    p50Ms, p95Ms, maxMs,
                    detailSumNanos[4] / 1e6, detailSumNanos[3] / 1e6, detailSumNanos[2] / 1e6,
                    detailSumNanos[1] / 1e6, detailSumNanos[0] / 1e6,
                    genEmptyCols, genTotalCols, downsampleEmptyCols, downsampleTotalCols,
                    parentUpdateEmptyCols, parentUpdateTotalCols, pageMismatchCount, totalPagePairsChecked);
            MaxYMod.LOGGER.info(line);
            source.sendSuccess(() -> Component.literal(line), false);
            if (summary != null) {
                source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
            }
        }

        // ---------------------------------------------------------------------
        // Item 6: Real ChunkWrapper + FullDataSourceV2.createFromChunk
        // ---------------------------------------------------------------------

        private static void runChunkConvertBench(
                CommandSourceStack source,
                MinecraftServer server,
                ServerLevel level,
                String modeName,
                ServerLevelWrapper levelWrapper,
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
                    if (chunk != null) {
                        chunks.add(chunk);
                    }
                }
            }
            if (chunks.isEmpty()) {
                source.sendFailure(Component.literal("MAXYBENCH_DHREAL no loaded chunks for chunk_convert"));
                return;
            }

            boolean paged = VerticalPages.isPaged(levelWrapper);
            int maxLight = level.getMaxLightLevel();

            // Run conversion on a dedicated DH worker thread (matching real DH behavior where ChunkWrapper is
            // snapshotted on the server thread and converted off-thread, avoiding server-thread section demand-loads).
            ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "DH-ChunkConvert-Worker");
                t.setDaemon(true);
                return t;
            });
            try {
                warmPool(worker, 1);
                GenerationTimings.reset();
                ServerBenchProfiler.begin(server, level, sessionLabel);
                long startNanos = System.nanoTime();

                long[] totals;
                try {
                    totals = worker.submit(() -> {
                        long emptyCols = 0L;
                        long cols = 0L;
                        long points = 0L;
                        long pages = 0L;
                        ArrayList<IChunkWrapper> nearby = new ArrayList<>(1);
                        for (int p = 0; p < passes; p++) {
                            for (int i = 0; i < chunks.size(); i++) {
                                LevelChunk chunk = chunks.get(i);
                                ChunkWrapper wrapper = new ChunkWrapper(chunk, levelWrapper);
                                wrapper.createDhHeightMaps();
                                nearby.clear();
                                nearby.add(wrapper);
                                DhLightingEngine.INSTANCE.bakeChunkBlockLighting(wrapper, nearby, maxLight);

                                int chunkX = chunk.getPos().x;
                                int chunkZ = chunk.getPos().z;
                                List<FullDataSourceV2> pageSources;
                                if (!paged) {
                                    pageSources = List.of(FullDataSourceV2.createFromChunk(levelWrapper, wrapper));
                                } else {
                                    int minY = wrapper.getMinNonEmptyHeight();
                                    int maxY = Math.max(minY, wrapper.getMaxNonEmptyHeight() - 1);
                                    int minPage = Math.max(0, VerticalPages.pageOf(levelWrapper, minY));
                                    int maxPage = Math.max(minPage, VerticalPages.pageOf(levelWrapper, maxY));
                                    pageSources = new ArrayList<>(maxPage - minPage + 1);
                                    for (int pageY = minPage; pageY <= maxPage; pageY++) {
                                        pageSources.add(LodDataBuilder.createFromChunk(levelWrapper, wrapper, pageY));
                                    }
                                }
                                try {
                                    NodeAudit a = auditChunkSources(pageSources, chunkX, chunkZ);
                                    emptyCols += a.emptyCols();
                                    cols += 256L;
                                    points += a.totalPoints();
                                    pages += a.totalPages();
                                } finally {
                                    for (FullDataSourceV2 ds : pageSources) {
                                        closeAllPages(ds);
                                    }
                                }
                            }
                        }
                        return new long[] {emptyCols, cols, points, pages};
                    }).get();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("DH chunk_convert interrupted", exception);
                } catch (ExecutionException exception) {
                    throw new RuntimeException("DH chunk_convert failed", exception.getCause());
                }

                long totalEmptyCols = totals[0];
                long totalCols = totals[1];
                long totalPoints = totals[2];
                long totalPages = totals[3];
                long elapsedNanos = Math.max(1L, System.nanoTime() - startNanos);
                double wallSec = elapsedNanos / 1e9;
                int totalChunks = chunks.size() * passes;

                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("mode", modeName);
                extra.put("suiteItem", "chunk_convert");
                extra.put("dimensionHeight", level.getHeight());
                extra.put("threads", 1);
                extra.put("units", totalChunks);
                extra.put("unitName", "chunks");
                extra.put("unitsPerSec", totalChunks / wallSec);
                extra.put("subUnits", totalPoints);
                extra.put("subUnitName", "points");
                extra.put("subUnitsPerSec", totalPoints / wallSec);
                extra.put("uniqueChunks", chunks.size());
                extra.put("passes", passes);
                extra.put("emptyCols", totalEmptyCols);
                extra.put("totalCols", totalCols);
                extra.put("totalPages", totalPages);
                ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

                String line = String.format(Locale.ROOT,
                        "MAXYBENCH_DHREAL item=chunk_convert mode=%s chunks=%d wallMs=%.1f chunks/s=%.1f "
                                + "emptyCols=%d/%d pages=%d pts=%d",
                        modeName, totalChunks, elapsedNanos / 1e6, totalChunks / wallSec,
                        totalEmptyCols, totalCols, totalPages, totalPoints);
                MaxYMod.LOGGER.info(line);
                source.sendSuccess(() -> Component.literal(line), false);
                if (summary != null) {
                    source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
                }
            } finally {
                worker.shutdownNow();
            }
        }

        // ---------------------------------------------------------------------
        // Helpers
        // ---------------------------------------------------------------------

        private static FullDataSourceV2 generateNode(
                DhRoughSurfaceGenerator roughGen, byte detailLevel, long secPos) {
            int posX = DhSectionPos.getX(secPos);
            int posZ = DhSectionPos.getZ(secPos);
            int minChunkX = DhSectionPos.getMinCornerBlockX(secPos) >> 4;
            int minChunkZ = DhSectionPos.getMinCornerBlockZ(secPos) >> 4;
            FullDataSourceV2 source = FullDataSourceV2.createEmpty(secPos);
            roughGen.generateSurface(
                    minChunkX, minChunkZ, posX, posZ, detailLevel, source,
                    EDhApiDistantGeneratorMode.SURFACE, ds -> {});
            return source;
        }

        private static NodeAudit generateAndAuditNode(
                DhRoughSurfaceGenerator roughGen, byte detailLevel, int posX, int posZ) {
            long secPos = DhSectionPos.encode((byte) (DhSectionPos.SECTION_BLOCK_DETAIL_LEVEL + detailLevel), posX, posZ);
            FullDataSourceV2 source = generateNode(roughGen, detailLevel, secPos);
            try {
                return auditDataSource(source);
            } finally {
                closeAllPages(source);
            }
        }

        private static List<FullDataSourceV2> allPages(FullDataSourceV2 root) {
            List<FullDataSourceV2> extras = root.getExtraPages();
            if (extras == null || extras.isEmpty()) {
                return List.of(root);
            }
            List<FullDataSourceV2> all = new ArrayList<>(1 + extras.size());
            all.add(root);
            all.addAll(extras);
            return all;
        }

        private static void closeAllPages(FullDataSourceV2 root) {
            // FullDataSourceV2.close() closes and clears its own extraPages internally.
            root.close();
        }

        private static void downsampleAllPages(FullDataSourceV2 childRoot, FullDataSourceV2 parentRoot, boolean paged) {
            childRoot.updateFromDataSource(parentRoot);
            if (!paged) {
                return;
            }
            List<FullDataSourceV2> parentExtras = parentRoot.getExtraPages();
            if (parentExtras == null) {
                return;
            }
            for (FullDataSourceV2 parentPage : parentExtras) {
                int pageY = DhSectionPos.getPageY(parentPage.getPos());
                FullDataSourceV2 childPage = childRoot.addPage(pageY);
                childPage.updateFromDataSource(parentPage);
            }
        }

        private static void updateAllPages(FullDataSourceV2 parentRoot, FullDataSourceV2 childRoot, boolean paged) {
            parentRoot.updateFromDataSource(childRoot);
            if (!paged) {
                return;
            }
            List<FullDataSourceV2> childExtras = childRoot.getExtraPages();
            if (childExtras == null) {
                return;
            }
            for (FullDataSourceV2 childPage : childExtras) {
                int pageY = DhSectionPos.getPageY(childPage.getPos());
                FullDataSourceV2 parentPage = parentRoot.getPage(pageY);
                if (parentPage == null) {
                    parentPage = parentRoot.addPage(pageY);
                }
                parentPage.updateFromDataSource(childPage);
            }
        }

        private static boolean parentCoversChildPages(FullDataSourceV2 parentRoot, FullDataSourceV2 childRoot) {
            List<FullDataSourceV2> childExtras = childRoot.getExtraPages();
            if (childExtras == null || childExtras.isEmpty()) {
                return true;
            }
            for (FullDataSourceV2 childPage : childExtras) {
                int pageY = DhSectionPos.getPageY(childPage.getPos());
                if (pageY == 0) {
                    continue;
                }
                if (parentRoot.getPage(pageY) == null) {
                    return false;
                }
            }
            return true;
        }

        private static NodeAudit auditDataSource(FullDataSourceV2 root) {
            List<FullDataSourceV2> pages = allPages(root);
            int width = root.getWidthInDataColumns();
            int empty = 0;
            int nonEmpty = 0;
            long totalPoints = 0L;
            for (int x = 0; x < width; x++) {
                for (int z = 0; z < width; z++) {
                    long colPts = 0L;
                    for (int p = 0; p < pages.size(); p++) {
                        LongArrayList col = pages.get(p).tryGetColumnAtRelPos(x, z);
                        if (col != null) {
                            colPts += col.size();
                        }
                    }
                    if (colPts == 0L) {
                        empty++;
                    } else {
                        nonEmpty++;
                        totalPoints += colPts;
                    }
                }
            }
            return new NodeAudit(empty, nonEmpty, pages.size(), totalPoints);
        }

        private static NodeAudit auditChunkSources(List<FullDataSourceV2> pageSources, int chunkX, int chunkZ) {
            int baseX = (chunkX & 3) * 16;
            int baseZ = (chunkZ & 3) * 16;
            int empty = 0;
            int nonEmpty = 0;
            long totalPoints = 0L;
            int pageCount = 0;
            List<FullDataSourceV2> all = new ArrayList<>(pageSources.size());
            for (FullDataSourceV2 ds : pageSources) {
                List<FullDataSourceV2> expanded = allPages(ds);
                all.addAll(expanded);
                pageCount += expanded.size();
            }
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    long colPts = 0L;
                    for (int p = 0; p < all.size(); p++) {
                        LongArrayList col = all.get(p).tryGetColumnAtRelPos(baseX + x, baseZ + z);
                        if (col != null) {
                            colPts += col.size();
                        }
                    }
                    if (colPts == 0L) {
                        empty++;
                    } else {
                        nonEmpty++;
                        totalPoints += colPts;
                    }
                }
            }
            return new NodeAudit(empty, nonEmpty, pageCount, totalPoints);
        }

        private static double percentileMs(long[] sortedNanos, double p) {
            if (sortedNanos.length == 0) {
                return 0.0D;
            }
            int idx = Math.min(sortedNanos.length - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.length) - 1));
            return sortedNanos[idx] / 1e6;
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
    }
}
