package com.maxy.selftest.bench;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nullable;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkMapDistanceManagerAccessor;
import com.maxy.mixin.DistanceManagerTicketsAccessor;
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
import com.mojang.authlib.GameProfile;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.SortedArraySet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Unified server benchmark & verification suite for MaxY 1.1:
 * <ul>
 *   <li>#1 {@code /maxy bench static}: static in-place spawn loading (pairs with {@code prepareLevels} 3D spawn pregen)</li>
 *   <li>#2 {@code /maxy bench tp}: static teleport generation &amp; reload using vanilla {@code POST_TELEPORT} ticket path</li>
 *   <li>#3 {@code /maxy bench move}: multi-speed movement strictly avoiding teleport / {@code POST_TELEPORT}</li>
 *   <li>#4 &amp; #5 {@code /maxy bench profile}: universal CPU-utilization &amp; memory profiler open to all runs</li>
 *   <li>#7 {@code /maxy bench dh}: pure-server Distant Horizons content consistency hash verifier</li>
 * </ul>
 */
public final class MaxYBenchSuite {
    private static final long PROBE_TICKS = 5L;
    private static final long STABLE_TICKS = 100L;
    private static final long MAX_RUN_TICKS = 24_000L;

    private enum Mode {
        IDLE, STATIC_SPAWN, TELEPORT, MOVE
    }

    private static Mode mode = Mode.IDLE;
    private static MinecraftServer server;
    private static ServerLevel level;
    @Nullable
    private static SectionRuntime runtime;
    private static boolean vanillaMode;
    private static CommandSourceStack feedback;
    private static FakePlayer player;
    private static String label = "";
    private static int ringInner;
    private static int ringOuter;
    private static int ringFar;

    // Static / Teleport state
    private static boolean tpDispatched;
    private static double tpX;
    private static double tpY;
    private static double tpZ;
    private static long phaseStartNanos;
    private static long phaseStartTick;
    private static long lastProbeTick;
    private static long lastChangeTick;
    private static long lastChangeNanos;
    private static String lastSignature = "";
    private static long installsAtStart;
    private static long innerCompleteMs;
    private static long outerCompleteMs;
    private static long farCompleteMs;

    // Multi-speed movement state (strictly non-teleport)
    private static String moveAxis = "x";
    private static int[] moveSpeeds = new int[0];
    private static int moveSpeedIndex;
    private static int moveSecondsPerSpeed;
    private static boolean moveSettling;
    private static double moveX;
    private static double moveY;
    private static double moveZ;
    private static double moveSegmentStartX;
    private static double moveSegmentStartY;
    private static double moveSegmentStartZ;
    private static long moveSegmentStartTick;
    private static long moveSegmentEndTick;
    private static long moveFinishedAtStart;
    private static long moveMissingInnerSum;
    private static int moveMissingInnerMax;
    private static int moveMissingInnerSamples;
    private static int movePostTeleportSeen;

    private MaxYBenchSuite() {
    }

    public static boolean active() {
        return mode != Mode.IDLE;
    }

    // ---- Universal profiler commands (#4 & #5)

    public static int profileStart(CommandSourceStack source, String profileLabel) {
        ServerBenchProfiler.begin(source.getServer(), source.getLevel(), profileLabel);
        source.sendSuccess(() -> Component.literal("MAXYBENCH profile started: " + profileLabel), false);
        return 1;
    }

    public static int profileStop(CommandSourceStack source) {
        ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(Map.of());
        if (summary == null) {
            source.sendFailure(Component.literal("MAXYBENCH no active profile session"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
        return 1;
    }

    // ---- #1: Static in-place spawn loading benchmark

    public static int startStaticSpawn(CommandSourceStack source, String runLabel, int inner, int outer, int far) {
        if (!prepareRun(source, runLabel, inner, outer, far)) {
            return 0;
        }
        BlockPos spawn = level.getSharedSpawnPos();
        int y = spawn.getY();
        spawnFakePlayer("maxy-bench-static", spawn.getX() + 0.5D, y, spawn.getZ() + 0.5D);
        mode = Mode.STATIC_SPAWN;
        beginTimedPhase(runLabel);
        String spawnInfo = vanillaMode
                ? "vanilla"
                : runtime.spawnViewProgress().loaded() + "/" + runtime.spawnViewProgress().total();
        say("STATIC_START label=" + runLabel + " pos=" + spawn.getX() + "," + y + "," + spawn.getZ()
                + " rings=" + inner + "/" + outer + "/" + far
                + " spawnView=" + spawnInfo);
        return 1;
    }

    // ---- #2: Static teleport generation & reload benchmark

    public static int startTeleport(
            CommandSourceStack source, String runLabel, int x, int y, int z, int inner, int outer, int far) {
        if (!prepareRun(source, runLabel, inner, outer, far)) {
            return 0;
        }
        BlockPos spawn = level.getSharedSpawnPos();
        spawnFakePlayer("maxy-bench-tp", spawn.getX() + 0.5D, spawn.getY(), spawn.getZ() + 0.5D);
        tpX = x + 0.5D;
        tpY = y;
        tpZ = z + 0.5D;
        tpDispatched = false;
        mode = Mode.TELEPORT;
        phaseStartTick = server.getTickCount();
        lastProbeTick = Long.MIN_VALUE;
        say("TP_PREPARE label=" + runLabel + " target=" + x + "," + y + "," + z
                + " rings=" + inner + "/" + outer + "/" + far);
        return 1;
    }

    // ---- #3: Multi-speed non-teleport movement benchmark

    public static int startMove(
            CommandSourceStack source,
            String runLabel,
            int x,
            int y,
            int z,
            String axis,
            String speedsCsv,
            int secondsPerSpeed,
            int inner,
            int outer,
            int far) {
        String[] parts = speedsCsv.split("[,_;]+");
        int[] parsed = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                parsed[i] = Math.max(1, Integer.parseInt(parts[i].trim()));
            } catch (NumberFormatException exception) {
                source.sendFailure(Component.literal("MAXYBENCH invalid speed: " + parts[i]));
                return 0;
            }
        }
        if (!prepareRun(source, runLabel, inner, outer, far)) {
            return 0;
        }
        moveAxis = axis.toLowerCase(Locale.ROOT);
        moveSpeeds = parsed;
        moveSpeedIndex = 0;
        moveSecondsPerSpeed = Math.max(5, secondsPerSpeed);
        moveX = x + 0.5D;
        moveY = Math.max(level.getMinBuildHeight() + 32.0D, Math.min(level.getMaxBuildHeight() - 32.0D, y));
        moveZ = z + 0.5D;
        spawnFakePlayer("maxy-bench-move", moveX, moveY, moveZ);
        moveSettling = true;
        phaseStartTick = server.getTickCount();
        lastProbeTick = Long.MIN_VALUE;
        lastChangeTick = phaseStartTick;
        lastSignature = "";
        mode = Mode.MOVE;
        say("MOVE_PREPARE label=" + runLabel + " start=" + x + "," + y + "," + z
                + " axis=" + moveAxis + " speeds=" + speedsCsv + " secPerSpeed=" + moveSecondsPerSpeed
                + " rings=" + inner + "/" + outer + "/" + far);
        return 1;
    }

    // ---- #7: Pure-server Distant Horizons consistency verifier

    public static int runDhVerify(
            CommandSourceStack source, String runLabel, int startChunkX, int startChunkZ, int grid, int stepChunks) {
        ServerLevel targetLevel = source.getLevel();
        SectionRuntime targetRuntime = SectionRuntime.get(targetLevel);
        if (targetRuntime == null) {
            source.sendFailure(Component.literal("MAXYBENCH_DH no section runtime"));
            return 0;
        }
        GenerationTimings.reset();
        ServerBenchProfiler.begin(source.getServer(), targetLevel, runLabel);
        long startNanos = System.nanoTime();

        // Path A: FarColumnSampler + FarColumns (rough far terrain across detail levels 0 and 2)
        FarColumnSampler sampler = FarColumnSampler.of(targetLevel, true);
        long roughD0Hash = 0xCBF29CE484222325L;
        long roughD2Hash = 0xCBF29CE484222325L;
        int roughD0Segments = 0;
        int roughD2Segments = 0;
        List<String> columnHashes = new ArrayList<>();
        if (sampler != null) {
            int[] details = {0, 2};
            for (int detail : details) {
                int blockStep = 1 << detail;
                int wide = grid + 2;
                int[][] heights = new int[wide * wide][];
                for (int gx = 0; gx < wide; gx++) {
                    for (int gz = 0; gz < wide; gz++) {
                        int bx = (startChunkX + (gx - 1) * stepChunks) * 16;
                        int bz = (startChunkZ + (gz - 1) * stepChunks) * 16;
                        heights[gx * wide + gz] = sampler.heights(bx, bz);
                    }
                }
                int[][] ranges = FarColumns.around(heights, wide);
                for (int gx = 0; gx < grid; gx++) {
                    for (int gz = 0; gz < grid; gz++) {
                        int bx = (startChunkX + gx * stepChunks) * 16 + blockStep;
                        int bz = (startChunkZ + gz * stepChunks) * 16 + blockStep;
                        int[] range = ranges[(gx + 1) * wide + (gz + 1)];
                        FarColumnSampler.Column column = sampler.column(bx, bz, range[0], range[1]);
                        long colHash = hashDhColumn(targetLevel, sampler, bx, bz, column);
                        if (detail == 0) {
                            roughD0Hash = mix(roughD0Hash, colHash);
                            roughD0Segments += column.segments().size();
                            columnHashes.add("d0:" + bx + "," + bz + "=" + Long.toHexString(colHash));
                        } else {
                            roughD2Hash = mix(roughD2Hash, colHash);
                            roughD2Segments += column.segments().size();
                        }
                    }
                }
            }
        }

        // Path B: ColumnSections.restoreSaved + TakenSections + nonAirRange + lightSources
        boolean savedOk = false;
        long savedHash = 0xCBF29CE484222325L;
        int savedLightSources = 0;
        int[] savedRange = {0, 0};
        SectionStorage storage = targetRuntime.getStorage();
        if (storage != null) {
            ChunkPos testChunkPos = new ChunkPos(startChunkX + 911, startChunkZ + 911);
            int testSectionY = Math.max(targetLevel.getMinSection() + 1, Math.min(targetLevel.getMaxSection() - 2, 4));
            long sectionKey = SectionPosKey.asLong(testChunkPos.x, testSectionY, testChunkPos.z);
            LevelChunkSection authored = new LevelChunkSection(targetLevel.registryAccess().registryOrThrow(Registries.BIOME));
            authored.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState(), false);
            authored.setBlockState(4, 5, 6, Blocks.GLOWSTONE.defaultBlockState(), false);
            authored.setBlockState(12, 13, 14, Blocks.DEEPSLATE.defaultBlockState(), false);
            SectionData data = new SectionData(sectionKey, SectionStatus.FULL);
            data.setSection(authored);
            storage.save(sectionKey, data);
            storage.flush();

            ProtoChunk sparseChunk = new ProtoChunk(
                    testChunkPos,
                    UpgradeData.EMPTY,
                    targetLevel,
                    targetLevel.registryAccess().registryOrThrow(Registries.BIOME),
                    null);
            ColumnSections.restoreSaved(sparseChunk, storage);
            SectionTable table = ColumnSections.table(sparseChunk);
            if (table != null) {
                TakenSections taken = new TakenSections(table);
                savedRange = ColumnSections.nonAirRange(sparseChunk, taken.all());
                LevelChunkSection restored = taken.get(testSectionY);
                if (restored != null) {
                    int[] lightCount = {0};
                    ColumnSections.lightSources(sparseChunk, testSectionY, restored, (p, s) -> lightCount[0]++);
                    savedLightSources = lightCount[0];
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                BlockState state = restored.getBlockState(x, y, z);
                                savedHash = mix(savedHash, BuiltInRegistries.BLOCK.getId(state.getBlock()));
                            }
                        }
                    }
                    savedOk = restored.getBlockState(1, 2, 3).is(Blocks.STONE)
                            && restored.getBlockState(4, 5, 6).is(Blocks.GLOWSTONE)
                            && restored.getBlockState(12, 13, 14).is(Blocks.DEEPSLATE)
                            && savedLightSources == 1
                            && savedRange[0] == testSectionY * 16
                            && savedRange[1] == testSectionY * 16 + 16;
                }
            }
            // Clean up synthetic test section so the world save stays untouched.
            storage.delete(sectionKey);
            storage.flush();
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("dhSamplerAvailable", sampler != null);
        extra.put("grid", grid);
        extra.put("stepChunks", stepChunks);
        extra.put("roughD0Hash", Long.toHexString(roughD0Hash));
        extra.put("roughD0Segments", roughD0Segments);
        extra.put("roughD2Hash", Long.toHexString(roughD2Hash));
        extra.put("roughD2Segments", roughD2Segments);
        extra.put("savedOk", savedOk);
        extra.put("savedHash", Long.toHexString(savedHash));
        extra.put("savedLightSources", savedLightSources);
        extra.put("savedRangeMin", savedRange[0]);
        extra.put("savedRangeMax", savedRange[1]);
        extra.put("elapsedMs", elapsedMs);
        extra.put("status", (sampler != null && savedOk) ? "PASS" : "FAIL");
        ServerBenchProfiler.Summary summary = ServerBenchProfiler.stop(extra);

        Path detailPath = resolveDetailPath(source.getServer(), runLabel + "-columns.txt");
        try {
            Files.createDirectories(detailPath.getParent());
            Files.writeString(detailPath, String.join("\n", columnHashes) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }

        String resultLine = String.format(Locale.ROOT,
                "MAXYBENCH_DH label=%s status=%s roughD0=%s(%d segs) roughD2=%s(%d segs) savedOk=%s savedHash=%s lights=%d ms=%d",
                runLabel, (sampler != null && savedOk) ? "PASS" : "FAIL",
                Long.toHexString(roughD0Hash), roughD0Segments,
                Long.toHexString(roughD2Hash), roughD2Segments,
                savedOk, Long.toHexString(savedHash), savedLightSources, elapsedMs);
        MaxYMod.LOGGER.info(resultLine);
        source.sendSuccess(() -> Component.literal(resultLine), false);
        if (summary != null) {
            source.sendSuccess(() -> Component.literal("MAXYBENCH " + summary.toLogLine()), false);
        }
        return (sampler != null && savedOk) ? 1 : 0;
    }

    private static long hashDhColumn(
            ServerLevel targetLevel, FarColumnSampler sampler, int bx, int bz, FarColumnSampler.Column column) {
        long h = 0xCBF29CE484222325L;
        for (int sy : column.surface()) {
            h = mix(h, sy);
        }
        for (FarColumns.Segment seg : column.segments()) {
            h = mix(h, seg.bottom());
            h = mix(h, seg.top());
            h = mix(h, seg.kind().ordinal());
            if (seg.kind() == FarColumns.Kind.FLUID) {
                h = mix(h, BuiltInRegistries.BLOCK.getId(sampler.fluid(bx, seg.bottom(), bz).getBlock()));
            }
            var biome = SectionWorldgenEntry.noiseBiome(
                    targetLevel, QuartPos.fromBlock(bx), QuartPos.fromBlock(seg.top() - 1), QuartPos.fromBlock(bz));
            int biomeId = targetLevel.registryAccess().registryOrThrow(Registries.BIOME).getId(biome.value());
            h = mix(h, biomeId);
        }
        return h;
    }

    private static long mix(long h, long value) {
        h ^= value;
        h *= 0x100000001B3L;
        return h;
    }

    // ---- Tick driver

    public static void onServerTickPre(ServerTickEvent.Pre event) {
        ServerBenchProfiler.onServerTickPre();
    }

    public static void onServerTickPost(ServerTickEvent.Post event) {
        ServerBenchProfiler.onServerTickPost();
        if (mode == Mode.IDLE || event.getServer() != server) {
            return;
        }
        try {
            switch (mode) {
                case STATIC_SPAWN -> tickStaticSettle();
                case TELEPORT -> tickTeleport();
                case MOVE -> tickMove();
                case IDLE -> {
                }
            }
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.error("MAXYBENCH failed in mode {}", mode, exception);
            abort("exception: " + exception);
        }
    }

    private static void tickStaticSettle() {
        long nowTick = server.getTickCount();
        if (nowTick - phaseStartTick > MAX_RUN_TICKS) {
            abort("timeout in STATIC_SPAWN");
            return;
        }
        if (lastProbeTick != Long.MIN_VALUE && nowTick - lastProbeTick < PROBE_TICKS) {
            return;
        }
        lastProbeTick = nowTick;

        if (vanillaMode) {
            VanillaViewReport v = inspectVanillaView(player.chunkPosition());
            trackVanillaMilestones(v);
            if (isVanillaSettled(nowTick, v)) {
                long settleMs = (lastChangeNanos - phaseStartNanos) / 1_000_000L;
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("mode", "vanilla_static_spawn");
                extra.put("rings", ringInner + "/" + ringOuter + "/" + ringFar);
                extra.put("settleMs", settleMs);
                extra.put("innerCompleteMs", innerCompleteMs);
                extra.put("outerCompleteMs", outerCompleteMs);
                extra.put("farCompleteMs", farCompleteMs);
                extra.put("innerChunksLoaded", v.innerLoaded());
                extra.put("innerChunksTotal", v.innerTotal());
                extra.put("farChunksLoaded", v.farLoaded());
                extra.put("farChunksTotal", v.farTotal());
                extra.put("dimensionHeight", level.getHeight());
                ServerBenchProfiler.stop(extra);
                say("STATIC_DONE label=" + label + " mode=vanilla settleMs=" + settleMs
                        + " innerMs=" + innerCompleteMs + " outerMs=" + outerCompleteMs + " farMs=" + farCompleteMs
                        + " chunks=" + v.farLoaded() + "/" + v.farTotal());
                cleanup();
            }
            return;
        }

        SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
        if (report == null) {
            abort("player lost view");
            return;
        }
        trackRingMilestones(report);
        if (isSettled(nowTick, report)) {
            long settleMs = (lastChangeNanos - phaseStartNanos) / 1_000_000L;
            long installs = runtime.installCount() - installsAtStart;
            SectionRuntime.SharingReport sharing = runtime.sharingReport();
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("mode", "static_spawn");
            extra.put("rings", ringInner + "/" + ringOuter + "/" + ringFar);
            extra.put("settleMs", settleMs);
            extra.put("innerCompleteMs", innerCompleteMs);
            extra.put("outerCompleteMs", outerCompleteMs);
            extra.put("farCompleteMs", farCompleteMs);
            extra.put("sectionsInstalled", installs);
            extra.put("innerLoaded", report.innerLoaded());
            extra.put("innerTotal", report.innerTotal());
            extra.put("outerLoaded", report.outerLoaded());
            extra.put("outerHolders", report.outerHolders());
            extra.put("farLoaded", report.farLoaded());
            extra.put("farHolders", report.farHolders());
            extra.put("sharingMismatches", sharing.membershipMismatches());
            extra.put("spawnLoaded", runtime.spawnViewProgress().loaded());
            extra.put("spawnTotal", runtime.spawnViewProgress().total());
            ServerBenchProfiler.stop(extra);
            say("STATIC_DONE label=" + label + " settleMs=" + settleMs
                    + " innerMs=" + innerCompleteMs + " outerMs=" + outerCompleteMs + " farMs=" + farCompleteMs
                    + " installed=" + installs + " mismatches=" + sharing.membershipMismatches());
            cleanup();
        }
    }

    private static void tickTeleport() {
        long nowTick = server.getTickCount();
        if (!tpDispatched) {
            // Let initial spawn view attach for 20 ticks, then execute a real POST_TELEPORT teleport.
            if (nowTick - phaseStartTick < 20L) {
                return;
            }
            tpDispatched = true;
            beginTimedPhase(label);
            // Match vanilla ServerPlayer.teleportTo(ServerLevel, x, y, z, ...): POST_TELEPORT ticket + move.
            ChunkPos destChunk = new ChunkPos(BlockPos.containing(tpX, tpY, tpZ));
            level.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, destChunk, 1, player.getId());
            player.absMoveTo(tpX, tpY, tpZ, player.getYRot(), player.getXRot());
            level.getChunkSource().move(player);
            say("TP_EXECUTED label=" + label + " to=" + Math.round(tpX) + "," + Math.round(tpY) + "," + Math.round(tpZ));
            return;
        }
        if (nowTick - phaseStartTick > MAX_RUN_TICKS) {
            abort("timeout in TELEPORT");
            return;
        }
        if (lastProbeTick != Long.MIN_VALUE && nowTick - lastProbeTick < PROBE_TICKS) {
            return;
        }
        lastProbeTick = nowTick;

        if (vanillaMode) {
            VanillaViewReport v = inspectVanillaView(player.chunkPosition());
            trackVanillaMilestones(v);
            if (isVanillaSettled(nowTick, v)) {
                long settleMs = (lastChangeNanos - phaseStartNanos) / 1_000_000L;
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("mode", "vanilla_teleport");
                extra.put("target", Math.round(tpX) + "," + Math.round(tpY) + "," + Math.round(tpZ));
                extra.put("rings", ringInner + "/" + ringOuter + "/" + ringFar);
                extra.put("settleMs", settleMs);
                extra.put("innerCompleteMs", innerCompleteMs);
                extra.put("outerCompleteMs", outerCompleteMs);
                extra.put("farCompleteMs", farCompleteMs);
                extra.put("innerChunksLoaded", v.innerLoaded());
                extra.put("innerChunksTotal", v.innerTotal());
                extra.put("farChunksLoaded", v.farLoaded());
                extra.put("farChunksTotal", v.farTotal());
                extra.put("dimensionHeight", level.getHeight());
                ServerBenchProfiler.stop(extra);
                say("TP_DONE label=" + label + " mode=vanilla settleMs=" + settleMs
                        + " innerMs=" + innerCompleteMs + " outerMs=" + outerCompleteMs + " farMs=" + farCompleteMs
                        + " chunks=" + v.farLoaded() + "/" + v.farTotal());
                cleanup();
            }
            return;
        }

        SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
        if (report == null) {
            abort("player lost view");
            return;
        }
        trackRingMilestones(report);
        if (isSettled(nowTick, report)) {
            long settleMs = (lastChangeNanos - phaseStartNanos) / 1_000_000L;
            long installs = runtime.installCount() - installsAtStart;
            SectionRuntime.SharingReport sharing = runtime.sharingReport();
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("mode", "teleport");
            extra.put("target", Math.round(tpX) + "," + Math.round(tpY) + "," + Math.round(tpZ));
            extra.put("rings", ringInner + "/" + ringOuter + "/" + ringFar);
            extra.put("settleMs", settleMs);
            extra.put("innerCompleteMs", innerCompleteMs);
            extra.put("outerCompleteMs", outerCompleteMs);
            extra.put("farCompleteMs", farCompleteMs);
            extra.put("sectionsInstalled", installs);
            extra.put("innerLoaded", report.innerLoaded());
            extra.put("innerTotal", report.innerTotal());
            extra.put("outerLoaded", report.outerLoaded());
            extra.put("outerHolders", report.outerHolders());
            extra.put("farLoaded", report.farLoaded());
            extra.put("farHolders", report.farHolders());
            extra.put("sharingMismatches", sharing.membershipMismatches());
            ServerBenchProfiler.stop(extra);
            say("TP_DONE label=" + label + " settleMs=" + settleMs
                    + " innerMs=" + innerCompleteMs + " outerMs=" + outerCompleteMs + " farMs=" + farCompleteMs
                    + " installed=" + installs + " mismatches=" + sharing.membershipMismatches());
            cleanup();
        }
    }

    private static void tickMove() {
        long nowTick = server.getTickCount();
        if (moveSettling) {
            if (nowTick - phaseStartTick > MAX_RUN_TICKS) {
                abort("timeout settling before MOVE");
                return;
            }
            if (lastProbeTick != Long.MIN_VALUE && nowTick - lastProbeTick < PROBE_TICKS) {
                return;
            }
            lastProbeTick = nowTick;
            if (vanillaMode) {
                VanillaViewReport v = inspectVanillaView(player.chunkPosition());
                if (isVanillaSettled(nowTick, v)) {
                    moveSettling = false;
                    startNextMoveSpeed(nowTick);
                }
                return;
            }
            SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
            if (report == null) {
                abort("player lost view before MOVE");
                return;
            }
            if (isSettled(nowTick, report)) {
                moveSettling = false;
                startNextMoveSpeed(nowTick);
            }
            return;
        }

        int speed = moveSpeeds[moveSpeedIndex];
        double step = speed / 20.0D;
        switch (moveAxis) {
            case "x" -> moveX += step;
            case "-x" -> moveX -= step;
            case "z" -> moveZ += step;
            case "-z" -> moveZ -= step;
            case "y" -> moveY += step;
            case "-y" -> moveY -= step;
            case "xz" -> {
                double d = step / Math.sqrt(2.0D);
                moveX += d;
                moveZ += d;
            }
            default -> moveX += step;
        }
        // Clamp Y inside build height with margin so vertical walks stay valid.
        moveY = Math.max(level.getMinBuildHeight() + 32.0D, Math.min(level.getMaxBuildHeight() - 32.0D, moveY));

        // Pure continuous movement: matches ServerGamePacketListenerImpl.handleMovePlayer without teleportTo/POST_TELEPORT.
        player.setDeltaMovement(Vec3.ZERO);
        player.absMoveTo(moveX, moveY, moveZ, player.getYRot(), player.getXRot());
        level.getChunkSource().move(player);

        if ((nowTick - moveSegmentStartTick) % 20L == 0L) {
            if (vanillaMode) {
                VanillaViewReport v = inspectVanillaView(player.chunkPosition());
                int missingChunks = v.innerTotal() - v.innerLoaded();
                moveMissingInnerSum += missingChunks;
                moveMissingInnerMax = Math.max(moveMissingInnerMax, missingChunks);
            } else {
                SectionRuntime.FrontStats front = runtime.frontStats();
                moveMissingInnerSum += front.missingInner();
                moveMissingInnerMax = Math.max(moveMissingInnerMax, front.missingInner());
            }
            moveMissingInnerSamples++;
            movePostTeleportSeen += countPostTeleportTickets(level);
        }

        if (nowTick >= moveSegmentEndTick) {
            long finished = vanillaMode ? 0L : (runtime.finishedInViewCount() - moveFinishedAtStart);
            double dist = Math.hypot(
                    Math.hypot(moveX - moveSegmentStartX, moveZ - moveSegmentStartZ),
                    moveY - moveSegmentStartY);
            double missingAvg = moveMissingInnerSamples == 0
                    ? 0.0D : moveMissingInnerSum / (double) moveMissingInnerSamples;

            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("mode", vanillaMode ? "vanilla_move" : "move");
            extra.put("axis", moveAxis);
            extra.put("speedBps", speed);
            extra.put("seconds", moveSecondsPerSpeed);
            extra.put("distanceBlocks", Math.round(dist));
            extra.put("rings", ringInner + "/" + ringOuter + "/" + ringFar);
            if (vanillaMode) {
                VanillaViewReport endView = inspectVanillaView(player.chunkPosition());
                extra.put("missingInnerChunksAvg", missingAvg);
                extra.put("missingInnerChunksMax", moveMissingInnerMax);
                extra.put("farChunksLoadedEnd", endView.farLoaded());
                extra.put("farChunksTotal", endView.farTotal());
                extra.put("dimensionHeight", level.getHeight());
            } else {
                SectionRuntime.FrontStats endFront = runtime.frontStats();
                extra.put("finishedInView", finished);
                extra.put("finishedInViewPerSec", finished / (double) moveSecondsPerSpeed);
                extra.put("missingInnerAvg", missingAvg);
                extra.put("missingInnerMax", moveMissingInnerMax);
                extra.put("missingInnerEnd", endFront.missingInner());
            }
            extra.put("postTeleportTicketsSeen", movePostTeleportSeen);
            ServerBenchProfiler.stop(extra);
            say(String.format(Locale.ROOT,
                    "MOVE_SPEED_DONE label=%s speed=%dbps axis=%s dist=%d finished/s=%.1f missingAvg=%.1f missingMax=%d postTpTickets=%d",
                    label + "_s" + speed, speed, moveAxis, Math.round(dist),
                    finished / (double) moveSecondsPerSpeed, missingAvg, moveMissingInnerMax, movePostTeleportSeen));

            moveSpeedIndex++;
            if (moveSpeedIndex >= moveSpeeds.length) {
                say("MOVE_DONE label=" + label + " speeds=" + moveSpeeds.length);
                cleanup();
            } else {
                startNextMoveSpeed(nowTick);
            }
        }
    }

    private static void startNextMoveSpeed(long nowTick) {
        int speed = moveSpeeds[moveSpeedIndex];
        String segLabel = label + "_s" + speed;
        moveSegmentStartX = moveX;
        moveSegmentStartY = moveY;
        moveSegmentStartZ = moveZ;
        moveSegmentStartTick = nowTick;
        moveSegmentEndTick = nowTick + 20L * moveSecondsPerSpeed;
        moveFinishedAtStart = vanillaMode ? 0L : runtime.finishedInViewCount();
        moveMissingInnerSum = 0L;
        moveMissingInnerMax = 0;
        moveMissingInnerSamples = 0;
        movePostTeleportSeen = 0;
        GenerationTimings.reset();
        ServerBenchProfiler.begin(server, level, segLabel);
        say("MOVE_SPEED_START label=" + segLabel + " speed=" + speed + "bps axis=" + moveAxis);
    }

    private static boolean prepareRun(CommandSourceStack source, String runLabel, int inner, int outer, int far) {
        if (mode != Mode.IDLE) {
            source.sendFailure(Component.literal("MAXYBENCH already running: " + mode));
            return false;
        }
        ServerLevel targetLevel = source.getLevel();
        SectionRuntime targetRuntime = SectionRuntime.get(targetLevel);
        boolean isVanilla = !Config.p3Enabled() || targetRuntime == null;
        server = source.getServer();
        level = targetLevel;
        vanillaMode = isVanilla;
        runtime = isVanilla ? null : targetRuntime;
        feedback = source;
        label = runLabel;
        ringInner = inner;
        ringOuter = outer;
        ringFar = far;
        return true;
    }

    private static void spawnFakePlayer(String name, double x, double y, double z) {
        GameProfile profile = new GameProfile(
                UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)), name);
        FakePlayer fake = FakePlayerFactory.get(level, profile);
        setRequestedViewDistance(fake, ringFar);
        fake.noPhysics = true;
        fake.setDeltaMovement(Vec3.ZERO);
        fake.setPos(x, y, z);
        level.addNewPlayer(fake);
        if (!vanillaMode && runtime != null) {
            runtime.setClientViewRings(fake.getUUID(), ringInner, ringOuter, ringFar);
        }
        player = fake;
    }

    private static void beginTimedPhase(String sessionLabel) {
        GenerationTimings.reset();
        phaseStartNanos = System.nanoTime();
        phaseStartTick = server.getTickCount();
        lastProbeTick = Long.MIN_VALUE;
        lastChangeTick = phaseStartTick;
        lastChangeNanos = phaseStartNanos;
        lastSignature = "";
        installsAtStart = vanillaMode ? 0L : runtime.installCount();
        innerCompleteMs = -1L;
        outerCompleteMs = -1L;
        farCompleteMs = -1L;
        ServerBenchProfiler.begin(server, level, sessionLabel);
    }

    private record VanillaViewReport(
            int innerLoaded, int innerTotal,
            int outerLoaded, int outerTotal,
            int farLoaded, int farTotal) {
    }

    private static VanillaViewReport inspectVanillaView(ChunkPos center) {
        int innerLoaded = 0, innerTotal = 0;
        int outerLoaded = 0, outerTotal = 0;
        int farLoaded = 0, farTotal = 0;
        var source = level.getChunkSource();
        for (int dz = -ringFar; dz <= ringFar; dz++) {
            for (int dx = -ringFar; dx <= ringFar; dx++) {
                int cx = center.x + dx;
                int cz = center.z + dz;
                if (!net.minecraft.server.level.ChunkTrackingView.isWithinDistance(
                        center.x, center.z, ringFar, cx, cz, false)) {
                    continue;
                }
                boolean loaded = source.getChunkNow(cx, cz) != null;
                farTotal++;
                if (loaded) {
                    farLoaded++;
                }
                if (net.minecraft.server.level.ChunkTrackingView.isWithinDistance(
                        center.x, center.z, ringOuter, cx, cz, false)) {
                    outerTotal++;
                    if (loaded) {
                        outerLoaded++;
                    }
                }
                if (net.minecraft.server.level.ChunkTrackingView.isWithinDistance(
                        center.x, center.z, ringInner, cx, cz, false)) {
                    innerTotal++;
                    if (loaded) {
                        innerLoaded++;
                    }
                }
            }
        }
        return new VanillaViewReport(innerLoaded, innerTotal, outerLoaded, outerTotal, farLoaded, farTotal);
    }

    private static void trackVanillaMilestones(VanillaViewReport report) {
        long ms = (System.nanoTime() - phaseStartNanos) / 1_000_000L;
        if (innerCompleteMs < 0L && report.innerTotal() > 0 && report.innerLoaded() == report.innerTotal()) {
            innerCompleteMs = ms;
            say("MILESTONE label=" + label + " innerCompleteMs=" + ms + " (" + report.innerLoaded() + "/" + report.innerTotal() + ")");
        }
        if (outerCompleteMs < 0L && report.outerTotal() > 0 && report.outerLoaded() == report.outerTotal()) {
            outerCompleteMs = ms;
            say("MILESTONE label=" + label + " outerCompleteMs=" + ms + " (" + report.outerLoaded() + "/" + report.outerTotal() + ")");
        }
        if (farCompleteMs < 0L && report.farTotal() > 0 && report.farLoaded() == report.farTotal()) {
            farCompleteMs = ms;
            say("MILESTONE label=" + label + " farCompleteMs=" + ms + " (" + report.farLoaded() + "/" + report.farTotal() + ")");
        }
    }

    private static boolean isVanillaSettled(long nowTick, VanillaViewReport report) {
        String sig = report.innerLoaded() + "/" + report.innerTotal()
                + ";" + report.outerLoaded() + "/" + report.outerTotal()
                + ";" + report.farLoaded() + "/" + report.farTotal();
        if (!sig.equals(lastSignature)) {
            lastSignature = sig;
            lastChangeTick = nowTick;
            lastChangeNanos = System.nanoTime();
        }
        boolean allLoaded = report.farTotal() > 0 && report.farLoaded() == report.farTotal();
        return allLoaded && (nowTick - lastChangeTick >= STABLE_TICKS);
    }

    private static void trackRingMilestones(SectionRuntime.ViewReport report) {
        long ms = (System.nanoTime() - phaseStartNanos) / 1_000_000L;
        if (innerCompleteMs < 0L && report.innerTotal() > 0 && report.innerLoaded() == report.innerTotal()) {
            innerCompleteMs = ms;
            say("MILESTONE label=" + label + " innerCompleteMs=" + ms + " (" + report.innerLoaded() + "/" + report.innerTotal() + ")");
        }
        if (outerCompleteMs < 0L && innerCompleteMs >= 0L && report.outerLoaded() >= report.outerHolders()) {
            outerCompleteMs = ms;
            say("MILESTONE label=" + label + " outerCompleteMs=" + ms + " (" + report.outerLoaded() + "/" + report.outerHolders() + ")");
        }
        if (farCompleteMs < 0L && outerCompleteMs >= 0L
                && report.farLoaded() >= report.farHolders() && report.pendingFarColumns() == 0) {
            farCompleteMs = ms;
            say("MILESTONE label=" + label + " farCompleteMs=" + ms + " (" + report.farLoaded() + "/" + report.farHolders() + ")");
        }
    }

    private static boolean isSettled(long nowTick, SectionRuntime.ViewReport report) {
        String sig = report.innerLoaded() + "/" + report.innerTotal()
                + ";" + report.outerLoaded() + "/" + report.outerHolders()
                + ";" + report.farLoaded() + "/" + report.farHolders()
                + ";" + report.pendingFarColumns();
        if (!sig.equals(lastSignature)) {
            lastSignature = sig;
            lastChangeTick = nowTick;
            lastChangeNanos = System.nanoTime();
        }
        boolean allLoaded = report.innerTotal() > 0
                && report.innerLoaded() == report.innerTotal()
                && report.outerLoaded() >= report.outerHolders()
                && report.farLoaded() >= report.farHolders()
                && report.pendingFarColumns() == 0;
        return allLoaded && (nowTick - lastChangeTick >= STABLE_TICKS);
    }

    private static int countPostTeleportTickets(ServerLevel targetLevel) {
        DistanceManager dm = ((ChunkMapDistanceManagerAccessor) targetLevel.getChunkSource()).maxy$distanceManager();
        int count = 0;
        for (SortedArraySet<Ticket<?>> set : ((DistanceManagerTicketsAccessor) dm).maxy$tickets().values()) {
            for (Ticket<?> ticket : set) {
                if (ticket.getType() == TicketType.POST_TELEPORT) {
                    count++;
                }
            }
        }
        return count;
    }

    private static void setRequestedViewDistance(ServerPlayer target, int viewDistance) {
        try {
            Field field = ServerPlayer.class.getDeclaredField("requestedViewDistance");
            field.setAccessible(true);
            field.setInt(target, viewDistance);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("cannot set requestedViewDistance", exception);
        }
    }

    private static Path resolveDetailPath(MinecraftServer targetServer, String fileName) {
        String customDir = System.getProperty("maxy.bench.dir");
        Path dir = customDir != null && !customDir.isBlank()
                ? Path.of(customDir)
                : targetServer.getServerDirectory().resolve("bench");
        return dir.resolve(fileName.replaceAll("[^A-Za-z0-9._-]", "_"));
    }

    private static void abort(String reason) {
        say("ABORT label=" + label + " reason=" + reason);
        ServerBenchProfiler.stop(Map.of("aborted", true, "reason", reason));
        cleanup();
    }

    private static void cleanup() {
        if (player != null && level != null) {
            if (runtime != null) {
                runtime.removeView(player.getUUID());
            }
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        }
        player = null;
        vanillaMode = false;
        mode = Mode.IDLE;
    }

    private static void say(String message) {
        String line = "MAXYBENCH " + message;
        MaxYMod.LOGGER.info(line);
        if (feedback != null) {
            feedback.sendSuccess(() -> Component.literal(line), false);
        }
    }
}
