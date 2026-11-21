package com.maxy.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.maxy.MaxYMod;
import com.maxy.debug.SectionNetworkProbe;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.ClientCommandHandler;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class MaxYClientAutoTest {
    private static final boolean ENABLED = Boolean.getBoolean("maxy.autotest")
            && !Boolean.getBoolean("maxy.autotest.skip");
    private static final boolean LIGHT_ONLY = Boolean.getBoolean("maxy.autotest.lightOnly");
    private static final String LIGHT_PLACE = System.getProperty("maxy.autotest.lightPlace", "");
    private static final int WORLD_STABLE_TICKS = 40;
    private static final int LIGHT_ONLY_SETTLE_TICKS = 100;
    /** Light-only runs: ticks to wait at least before sampling (time for the server's light work). */
    private static final int LIGHT_ONLY_MIN_TICKS = Integer.getInteger("maxy.autotest.lightMinTicks", 0);
    private static final int LIGHT_ONLY_REPORT_TICKS = 40;
    private static final int FREECAM_STATIC_TICKS = 20;
    private static final int STATIC_TICKS_PER_POSITION = 30;
    private static final int STATIC_SAMPLE_INTERVAL = 5;
    private static final int BOUNDARY_SETTLE_TICKS = 20;
    private static final int BOUNDARY_OSCILLATION_TICKS = 20;
    private static final int BOUNDARY_SAMPLE_INTERVAL = 5;
    private static final int CONTINUOUS_WARMUP_TICKS = 20;
    private static final int CONTINUOUS_SETTLE_TICKS = 20;
    private static final int CONTINUOUS_SERVER_SAMPLE_INTERVAL = 5;
    private static final int CONTINUOUS_LOG_INTERVAL = 5;
    private static final int RESTORE_TICKS = 20;
    private static final int IDLE_TICKS = 300;
    private static final int FINALIZATION_FALLBACK_TICKS = 200;
    private static final int BOUNDARY_FAILURE_TRANSITIONS = 2;
    private static final int[] VERTICAL_SECTION_OFFSETS = {-4, -3, -2, -1, 0, 1, 2, 3, 4, 6, 8, 12};
    private static final double SECTION_BLOCKS = 16.0D;
    private static final double SECTION_CENTER = 8.0D;
    private static final double CAMERA_ERROR_TOLERANCE = 0.05D;
    private static final double PLAYER_DRIFT_TOLERANCE = 0.5D;
    private static final double RESTORE_TOLERANCE = 0.05D;

    private static final List<String> FAILURES = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> WARNINGS = Collections.synchronizedList(new ArrayList<>());
    private static final AtomicBoolean COMPLETED = new AtomicBoolean();
    private static final AtomicBoolean RESULT_LOGGED = new AtomicBoolean();

    private static Stage stage = Stage.WAIT_WORLD;
    private static int stageTicks;
    private static int stableWorldTicks;
    private static ResourceKey<Level> stableDimension;
    private static int runTicks;
    private static boolean optionsConfigured;
    private static boolean finalizationScheduled;
    private static int finalizationFallbackTicks;
    private static boolean verifyWarningLogged;
    private static boolean teleportDispatched;
    private static boolean lightChecksDispatched;
    private static boolean lightPlaceDispatched;

    private static Vec3 baselinePlayerPos = Vec3.ZERO;
    private static SectionPos baselinePlayerSection = SectionPos.of(0, 0, 0);
    private static SectionPos baselineCameraSection = SectionPos.of(0, 0, 0);
    private static int baselineLoadedChunks;
    private static int baselineTotalSections;
    private static double maxClientPlayerDrift;
    private static double maxCameraError;
    private static volatile double maxServerPlayerDrift;
    private static volatile Vec3 baselineServerPlayerPos;
    private static volatile int baselineVerifyProblems = -1;
    private static volatile int lastVerifyProblems = -1;
    private static volatile int maxVerifyProblems = -1;
    private static volatile String firstVerifyProblem = "";

    private static final List<VerticalTarget> VERTICAL_TARGETS = new ArrayList<>();
    private static final List<StaticProbe> STATIC_PROBES = new ArrayList<>();
    private static final List<ClientScanSample> BOUNDARY_CLIENT_SAMPLES = new ArrayList<>();
    private static final List<ServerScanSample> BOUNDARY_SERVER_SAMPLES = Collections.synchronizedList(new ArrayList<>());
    private static final List<ClientScanSample> CONTINUOUS_CLIENT_SAMPLES = new ArrayList<>();
    private static final List<ServerScanSample> CONTINUOUS_SERVER_SAMPLES = Collections.synchronizedList(new ArrayList<>());

    private static int playerSectionY;
    private static double scanCameraX;
    private static double scanCameraZ;
    private static int staticScanIndex;
    private static int staticProbeTicks;
    private static int staticSampleIndex;
    private static double boundaryY;
    private static double boundaryLowerY;
    private static double boundaryUpperY;
    private static int boundaryTicks;
    private static int boundaryFlips;
    private static double continuousStartY;
    private static double continuousEndY;
    private static double continuousY;
    private static int continuousTick;
    private static int continuousDirection = 1;
    private static int continuousPass;
    private static int continuousDirectionChanges;
    private static int verticalCameraSectionFlips;
    private static int verticalRenderedFlips;
    private static int verticalServerFlips;
    private static int flickerPositionCount;
    private static int churnWarnings;

    private MaxYClientAutoTest() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!ENABLED || COMPLETED.get()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.options != null && !optionsConfigured) {
            mc.options.pauseOnLostFocus = false;
            optionsConfigured = true;
        }

        if (mc.level == null || mc.player == null) {
            if (stage != Stage.WAIT_WORLD && !finalizationScheduled) {
                addFailure("level or player became unavailable during " + stage);
                finish(mc);
            }
            tickFinalizationFallback(mc);
            return;
        }

        runTicks++;
        if (finalizationScheduled) {
            tickFinalizationFallback(mc);
            return;
        }

        try {
            if (stage == Stage.WAIT_WORLD) {
                if (!teleportDispatched) {
                    teleportDispatched = dispatchTeleport(mc);
                }
                ResourceKey<Level> dimension = mc.level.dimension();
                if (!dimension.equals(stableDimension)) {
                    stableDimension = dimension;
                    stableWorldTicks = 0;
                }
                stableWorldTicks++;
                if (stableWorldTicks >= WORLD_STABLE_TICKS) {
                    if (LIGHT_ONLY) {
                        startLightOnlyCheck(mc);
                    } else {
                        startRun(mc);
                    }
                }
                return;
            }

            if (stage == Stage.DONE) {
                return;
            }

            stageTicks++;
            tickStage(mc);
        } catch (RuntimeException exception) {
            addFailure("exception during " + stage + ": " + exception);
            MaxYMod.LOGGER.error("[MaxYAutoTest] harness exception during {}", stage, exception);
            finish(mc);
        }
    }

    private static void startLightOnlyCheck(Minecraft mc) {
        baselinePlayerPos = mc.player.position();
        baselinePlayerSection = SectionPos.of(mc.player.blockPosition());
        baselineCameraSection = SectionPos.of(currentCameraPos(mc));
        baselineLoadedChunks = mc.level.getChunkSource().getLoadedChunksCount();
        baselineTotalSections = (int) mc.levelRenderer.getTotalSections();
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] LIGHT_ONLY START playerSection={} cameraSection={} loadedChunks={}",
                section(baselinePlayerSection),
                section(baselineCameraSection),
                baselineLoadedChunks);
        SectionNetworkProbe.reset();
        SectionNetworkProbe.enabled = true;
        if (!LIGHT_PLACE.isBlank()) {
            ClientCommandHandler.runCommand("maxyclientlight record");
        }
        scheduleLightPlacement(mc);
        stage = Stage.LIGHT_ONLY;
        stageTicks = 0;
    }

    private static void scheduleLightPlacement(Minecraft mc) {
        if (lightPlaceDispatched || LIGHT_PLACE.isBlank()) {
            return;
        }

        lightPlaceDispatched = true;
        String[] parts = LIGHT_PLACE.split(",");
        if (parts.length != 3) {
            addWarning("invalid light placement '" + LIGHT_PLACE + "' (expected x,y,z)");
            return;
        }

        int x;
        int y;
        int z;
        try {
            x = Integer.parseInt(parts[0].trim());
            y = Integer.parseInt(parts[1].trim());
            z = Integer.parseInt(parts[2].trim());
        } catch (NumberFormatException exception) {
            addWarning("invalid light placement '" + LIGHT_PLACE + "': " + exception.getMessage());
            return;
        }

        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            addWarning("light placement requested without an integrated server");
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        server.execute(() -> {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                addWarning("light placement dimension is not available: " + dimension.location());
                return;
            }

            ChunkPos chunkPos = new ChunkPos(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
            int roofY = y + 2;
            for (int localX = 0; localX < 16; localX++) {
                for (int localZ = 0; localZ < 16; localZ++) {
                    level.setBlock(
                            new BlockPos(chunkPos.getMinBlockX() + localX, roofY, chunkPos.getMinBlockZ() + localZ),
                            Blocks.STONE.defaultBlockState(),
                            3);
                }
            }
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] LIGHT_PLACE chunk={} roofY={} sample={}",
                    chunkPos,
                    roofY,
                    vec(new Vec3(x, y, z)));
        });
    }

    private static void startRun(Minecraft mc) {
        resetScanStats();
        baselinePlayerPos = mc.player.position();
        baselinePlayerSection = SectionPos.of(mc.player.blockPosition());
        baselineCameraSection = SectionPos.of(currentCameraPos(mc));
        baselineLoadedChunks = mc.level.getChunkSource().getLoadedChunksCount();
        baselineTotalSections = (int) mc.levelRenderer.getTotalSections();
        maxClientPlayerDrift = 0.0D;
        maxCameraError = 0.0D;

        scanCameraX = baselinePlayerPos.x;
        scanCameraZ = baselinePlayerPos.z;
        playerSectionY = SectionPos.blockToSectionCoord(mc.player.blockPosition().getY());
        prepareVerticalTargets(mc);

        takeClientSample(mc, "BASELINE");
        scheduleServerSample(mc, "BASELINE");
        removeCrashProneEntities(mc);
        runLightTargetChecks();

        FreeCamera.toggle(mc);
        if (!FreeCamera.isActive()) {
            addFailure("freecam did not activate");
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] ACTIVE state=FREECAM_ON cameraPos={} playerPos={} playerSection={} playerSectionY={} "
                        + "verticalOffsets={} cameraX={} cameraZ={}",
                vec(FreeCamera.getPosition()),
                vec(mc.player.position()),
                section(baselinePlayerSection),
                playerSectionY,
                verticalOffsets(),
                formatDecimal(scanCameraX),
                formatDecimal(scanCameraZ));
        stage = Stage.FREECAM_STATIC;
        stageTicks = 0;
    }

    private static void tickStage(Minecraft mc) {
        switch (stage) {
            case FREECAM_STATIC -> {
                trackSanity(mc);
                if (stageTicks < FREECAM_STATIC_TICKS) {
                    return;
                }

                takeClientSample(mc, "FREECAM_ON_STATIC");
                scheduleServerSample(mc, "FREECAM_ON_STATIC");
                logPlayerDriftSanity();
                startStaticScan(mc);
            }
            case STATIC_SCAN -> {
                tickStaticScan(mc);
            }
            case BOUNDARY_SETTLE -> {
                trackSanity(mc);
                applyBoundaryCamera(mc, stageTicks);
                if (stageTicks < BOUNDARY_SETTLE_TICKS) {
                    return;
                }

                startBoundaryOscillation(mc);
            }
            case BOUNDARY_OSCILLATION -> {
                tickBoundaryOscillation(mc);
            }
            case CONTINUOUS_WARMUP -> {
                trackSanity(mc);
                applyVerticalCamera(mc, continuousStartY);
                if (stageTicks < CONTINUOUS_WARMUP_TICKS) {
                    return;
                }

                startContinuousScan(mc);
            }
            case CONTINUOUS -> {
                tickContinuousScan(mc);
            }
            case CONTINUOUS_SETTLE -> {
                trackSanity(mc);
                if (stageTicks < CONTINUOUS_SETTLE_TICKS) {
                    return;
                }

                evaluateContinuousScan(mc);
                logPlayerDriftSanity();

                Vec3 cameraBeforeOff = FreeCamera.getPosition();
                FreeCamera.toggle(mc);
                if (FreeCamera.isActive()) {
                    addFailure("freecam remained active after toggle off");
                } else {
                    MaxYMod.LOGGER.info("[MaxYAutoTest] ACTIVE state=FREECAM_OFF cameraPos={} playerPos={}",
                            vec(cameraBeforeOff), vec(mc.player.position()));
                }
                stage = Stage.RESTORE;
                stageTicks = 0;
            }
            case LIGHT_ONLY -> {
                if (!lightChecksDispatched) {
                    if (stageTicks < LIGHT_ONLY_MIN_TICKS
                            || stageTicks < LIGHT_ONLY_SETTLE_TICKS && !lightTargetsLoaded(mc)) {
                        return;
                    }

                    runLightTargetChecks();
                    lightChecksDispatched = true;
                    stageTicks = 0;
                    return;
                }

                if (stageTicks < LIGHT_ONLY_REPORT_TICKS) {
                    return;
                }

                takeClientSample(mc, "LIGHT_ONLY_DONE");
                MaxYMod.LOGGER.info("[MaxYAutoTest] LIGHT_ONLY COMPLETE");
                stage = Stage.DONE;
                finish(mc);
            }
            case RESTORE -> {
                if (stageTicks < RESTORE_TICKS) {
                    return;
                }

                takeClientSample(mc, "RESTORE");
                scheduleServerSample(mc, "RESTORE");

                double restoreDrift = mc.player.position().distanceTo(baselinePlayerPos);
                if (restoreDrift > RESTORE_TOLERANCE) {
                    addFailure("player was not restored after freecam off: drift=" + formatDecimal(restoreDrift));
                }
                if (FreeCamera.isActive()) {
                    addFailure("freecam is still active during restore sample");
                }
                if (maxCameraError > CAMERA_ERROR_TOLERANCE) {
                    addFailure("render camera did not follow free camera target: maxError="
                            + formatDecimal(maxCameraError));
                }

                MaxYMod.LOGGER.info("[MaxYAutoTest] STATE state=IDLE runTick={} restoreDrift={} idleTicks={}",
                        runTicks, formatDecimal(restoreDrift), IDLE_TICKS);
                stage = Stage.IDLE;
                stageTicks = 0;
            }
            case IDLE -> {
                if (stageTicks < IDLE_TICKS) {
                    return;
                }

                MaxYMod.LOGGER.info("[MaxYAutoTest] STATE state=DONE runTick={}", runTicks);
                stage = Stage.DONE;
                finish(mc);
            }
            default -> {
            }
        }
    }

    private static void removeCrashProneEntities(Minecraft mc) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        server.execute(() -> {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                return;
            }

            List<Entity> endermen = new ArrayList<>();
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof EnderMan) {
                    endermen.add(entity);
                }
            }
            for (Entity enderman : endermen) {
                enderman.discard();
            }
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] PREP dimension={} removedEndermen={}",
                    dimension.location(),
                    endermen.size());
        });
    }

    private static boolean dispatchTeleport(Minecraft mc) {
        String target = System.getProperty("maxy.autotest.teleport", "");
        if (target.isBlank()) {
            return true;
        }

        String[] parts = target.split(",");
        if (parts.length != 3) {
            addFailure("invalid autotest teleport '" + target + "' (expected x,y,z)");
            return true;
        }

        double x;
        double y;
        double z;
        try {
            x = Double.parseDouble(parts[0].trim());
            y = Double.parseDouble(parts[1].trim());
            z = Double.parseDouble(parts[2].trim());
        } catch (NumberFormatException exception) {
            addFailure("invalid autotest teleport '" + target + "': " + exception.getMessage());
            return true;
        }

        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return false;
        }

        UUID playerId = mc.player.getUUID();
        ServerPlayer serverPlayer = server.getPlayerList().getPlayer(playerId);
        if (serverPlayer == null) {
            return false;
        }

        ResourceKey<Level> dimension = teleportDimension(mc);
        server.execute(() -> {
            ServerLevel level = server.getLevel(dimension);
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (level == null || player == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] TELEPORT available=false dimension={} target={}",
                        dimension.location(),
                        vec(new Vec3(x, y, z)));
                return;
            }

            player.teleportTo(level, x, y, z, player.getYRot(), player.getXRot());
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] TELEPORT dimension={} target={} playerPos={}",
                    dimension.location(),
                    vec(new Vec3(x, y, z)),
                    vec(player.position()));
        });
        return true;
    }

    private static ResourceKey<Level> teleportDimension(Minecraft mc) {
        String value = System.getProperty("maxy.autotest.teleportDimension", "");
        if (value.isBlank()) {
            return mc.level.dimension();
        }

        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(value.trim()));
    }

    private static boolean lightTargetsLoaded(Minecraft mc) {
        String targets = System.getProperty("maxy.autotest.lightTargets", "");
        if (targets.isBlank()) {
            return true;
        }

        for (String target : targets.split(";")) {
            String value = target.trim();
            if (value.isEmpty()) {
                continue;
            }

            String[] parts = value.split(",");
            if (parts.length != 3) {
                return true;
            }

            try {
                int chunkX = SectionPos.blockToSectionCoord(Integer.parseInt(parts[0].trim()));
                int chunkZ = SectionPos.blockToSectionCoord(Integer.parseInt(parts[2].trim()));
                if (mc.level.getChunkSource().getChunk(chunkX, chunkZ, false) == null) {
                    return false;
                }
            } catch (NumberFormatException exception) {
                return true;
            }
        }

        return true;
    }

    private static void runLightTargetChecks() {
        String targets = System.getProperty("maxy.autotest.lightTargets", "");
        if (targets.isBlank()) {
            return;
        }

        if (ClientCommandHandler.getDispatcher() == null) {
            addWarning("light target checks were requested before client commands were available");
            return;
        }

        for (String target : targets.split(";")) {
            String value = target.trim();
            if (value.isEmpty()) {
                continue;
            }

            String[] parts = value.split(",");
            if (parts.length != 3) {
                addFailure("invalid light target '" + value + "' (expected x,y,z)");
                continue;
            }

            try {
                BlockPos pos = new BlockPos(
                        Integer.parseInt(parts[0].trim()),
                        Integer.parseInt(parts[1].trim()),
                        Integer.parseInt(parts[2].trim()));
                String command = "maxyclientlight " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
                boolean handled = ClientCommandHandler.runCommand(command);
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] LIGHT_CHECK command={} target={} dispatched={}",
                        command,
                        vec(Vec3.atCenterOf(pos)),
                        handled);
                if (!handled) {
                    addWarning("light target command was not handled: " + command);
                }
                if (!LIGHT_PLACE.isBlank()) {
                    ClientCommandHandler.runCommand(
                            "maxyclientlight pull " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
                }
            } catch (NumberFormatException exception) {
                addFailure("invalid light target '" + value + "': " + exception.getMessage());
            } catch (RuntimeException exception) {
                addFailure("light target check failed for '" + value + "': " + exception);
            }
        }
    }

    private static void prepareVerticalTargets(Minecraft mc) {
        VERTICAL_TARGETS.clear();
        int minSection = mc.level.getMinSection();
        int maxSection = mc.level.getMaxSection();
        double minY = mc.level.getMinBuildHeight();
        double maxY = mc.level.getMaxBuildHeight() - 1.0D;
        for (int offsetSections : VERTICAL_SECTION_OFFSETS) {
            int rawSectionY = playerSectionY + offsetSections;
            int sectionY = Math.max(minSection, Math.min(maxSection - 1, rawSectionY));
            boolean clamped = sectionY != rawSectionY;
            double targetY = Math.max(minY, Math.min(maxY, sectionY * SECTION_BLOCKS + SECTION_CENTER));
            if (!VERTICAL_TARGETS.isEmpty()
                    && VERTICAL_TARGETS.get(VERTICAL_TARGETS.size() - 1).sectionY() == sectionY) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE TARGET offsetSections=+{} skipped=true reason=duplicate-after-clamp sectionY={}",
                        offsetSections,
                        sectionY);
                continue;
            }

            VERTICAL_TARGETS.add(new VerticalTarget(offsetSections, sectionY, targetY, clamped));
        }
    }

    private static void startStaticScan(Minecraft mc) {
        if (!ensureFreecamActive(mc, "STATIC_SCAN_START")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        STATIC_PROBES.clear();
        staticScanIndex = 0;
        staticProbeTicks = 0;
        staticSampleIndex = 0;
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE SCAN START playerSection={} playerSectionY={} cameraX={} cameraZ={} "
                        + "offsetsSections={} holdTicks={} sampleEveryTicks={}",
                section(baselinePlayerSection),
                playerSectionY,
                formatDecimal(scanCameraX),
                formatDecimal(scanCameraZ),
                verticalOffsets(),
                STATIC_TICKS_PER_POSITION,
                STATIC_SAMPLE_INTERVAL);
        beginStaticProbe(mc);
        stage = Stage.STATIC_SCAN;
        stageTicks = 0;
    }

    private static void beginStaticProbe(Minecraft mc) {
        VerticalTarget target = VERTICAL_TARGETS.get(staticScanIndex);
        StaticProbe probe = new StaticProbe(target);
        STATIC_PROBES.add(probe);
        staticProbeTicks = 0;
        staticSampleIndex = 0;
        applyVerticalCamera(mc, target.y());
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE POSITION offsetSections=+{} targetSectionY={} targetY={} clamped={} "
                        + "cameraPos={} holdTicks={} sampleEveryTicks={}",
                target.offsetSections(),
                target.sectionY(),
                formatDecimal(target.y()),
                target.clamped(),
                vec(FreeCamera.getPosition()),
                STATIC_TICKS_PER_POSITION,
                STATIC_SAMPLE_INTERVAL);
    }

    private static void tickStaticScan(Minecraft mc) {
        trackSanity(mc);
        if (!ensureFreecamActive(mc, "STATIC_SCAN_TICK")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        if (staticScanIndex >= STATIC_PROBES.size()) {
            startBoundarySettle(mc);
            return;
        }

        StaticProbe probe = STATIC_PROBES.get(staticScanIndex);
        applyVerticalCamera(mc, probe.target.y());
        staticProbeTicks++;
        if (staticProbeTicks % STATIC_SAMPLE_INTERVAL == 0) {
            staticSampleIndex++;
            takeStaticClientSample(mc, probe, staticSampleIndex);
            scheduleStaticServerSample(mc, probe, staticSampleIndex);
        }

        if (staticProbeTicks >= STATIC_TICKS_PER_POSITION) {
            evaluateStaticProbe(probe);
            staticScanIndex++;
            if (staticScanIndex >= VERTICAL_TARGETS.size()) {
                MaxYMod.LOGGER.info("[MaxYAutoTest] EDGE SCAN COMPLETE positions={}", STATIC_PROBES.size());
                startBoundarySettle(mc);
            } else {
                beginStaticProbe(mc);
            }
        }
    }

    private static void takeStaticClientSample(Minecraft mc, StaticProbe probe, int sampleIndex) {
        Vec3 cameraPos = currentCameraPos(mc);
        SectionPos cameraSection = SectionPos.of(cameraPos);
        SectionPos playerSection = SectionPos.of(mc.player.blockPosition());
        boolean cameraChunkLoaded = isClientChunkLoaded(mc, cameraSection);
        int renderedSections = mc.levelRenderer.countRenderedSections();
        double cameraError = currentCameraError(mc);
        ClientScanSample sample = new ClientScanSample(
                sampleIndex,
                probe.target.offsetSections(),
                cameraSection.asLong(),
                cameraChunkLoaded,
                renderedSections,
                playerSection.asLong());
        probe.clientSamples.add(sample);

        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE_CLIENT offsetSections=+{} sample={} cameraSection={} cameraPos={} "
                        + "cameraChunkLoaded={} renderedSections={} playerSection={} loadedChunks={} cameraError={}",
                probe.target.offsetSections(),
                sampleIndex,
                section(cameraSection),
                vec(cameraPos),
                cameraChunkLoaded,
                renderedSections,
                section(playerSection),
                mc.level.getChunkSource().getLoadedChunksCount(),
                formatDecimal(cameraError));
    }

    private static void scheduleStaticServerSample(Minecraft mc, StaticProbe probe, int sampleIndex) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            addFailure("no integrated server for freecam assertion at offsetSections=+"
                    + probe.target.offsetSections());
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] EDGE_SERVER offsetSections=+{} sample={} available=false reason=no-integrated-server",
                    probe.target.offsetSections(),
                    sampleIndex);
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        SectionPos cameraSection = SectionPos.of(currentCameraPos(mc));
        int offsetSections = probe.target.offsetSections();
        server.execute(() -> logStaticServerSample(
                server,
                dimension,
                probe,
                offsetSections,
                sampleIndex,
                cameraSection));
    }

    private static void logStaticServerSample(
            MinecraftServer server,
            ResourceKey<Level> dimension,
            StaticProbe probe,
            int offsetSections,
            int sampleIndex,
            SectionPos cameraSection) {
        try {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE_SERVER offsetSections=+{} sample={} available=false reason=dimension-not-loaded",
                        offsetSections,
                        sampleIndex);
                return;
            }

            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE_SERVER offsetSections=+{} sample={} available=false reason=runtime-unavailable",
                        offsetSections,
                        sampleIndex);
                return;
            }

            CameraSectionSnapshot state = snapshotCameraSection(runtime, cameraSection);
            SectionRuntime.SectionStats stats = runtime.snapshot();
            probe.serverSamples.add(new ServerScanSample(
                    sampleIndex,
                    offsetSections,
                    cameraSection.asLong(),
                    state.loaded(),
                    state.active(),
                    state.holderPresent(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.holderReferences(),
                    state.tickets()));
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] EDGE_SERVER offsetSections=+{} sample={} cameraSection={} "
                            + "cameraSectionLoaded={} cameraSectionActive={} cameraSectionHolder={} "
                            + "cameraHolderStatus={} cameraHolderTicket={} cameraHolderRefs={} cameraTickets={} "
                            + "activeSections={} holders={} serverTick={}",
                    offsetSections,
                    sampleIndex,
                    section(cameraSection),
                    state.loaded(),
                    state.active(),
                    state.holderPresent(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.holderReferences(),
                    state.tickets(),
                    stats.activeSections(),
                    stats.holders(),
                    server.getTickCount());
        } catch (RuntimeException exception) {
            addFailure("server static sample failed at offsetSections=+" + offsetSections + ": " + exception);
            MaxYMod.LOGGER.error("[MaxYAutoTest] server static sample failed at offsetSections=+{}", offsetSections, exception);
        }
    }

    private static void evaluateStaticProbe(StaticProbe probe) {
        List<ClientScanSample> clientSamples = snapshot(probe.clientSamples);
        List<ServerScanSample> serverSamples = snapshot(probe.serverSamples);
        serverSamples.sort(Comparator.comparingInt(ServerScanSample::sampleIndex));

        int clientLoadedFlips = countClientLoadedChanges(clientSamples);
        int clientUnloadFlips = countClientUnloads(clientSamples);
        int renderedFlips = countClientRenderedChanges(clientSamples);
        int serverLoadedFlips = countServerLoadedChanges(serverSamples);
        int serverUnloadFlips = countServerUnloads(serverSamples);
        int serverActiveFlips = countServerActiveChanges(serverSamples);
        int holderFlips = countServerHolderChanges(serverSamples);
        int ticketFlips = countServerTicketChanges(serverSamples);
        int serverStateFlips = countServerStateChanges(serverSamples);

        verticalCameraSectionFlips += clientLoadedFlips;
        verticalRenderedFlips += renderedFlips;
        verticalServerFlips += serverStateFlips;

        boolean fatalFlicker = clientUnloadFlips > 0 || serverUnloadFlips > 0;
        boolean flicker = fatalFlicker
                || clientLoadedFlips >= 2
                || serverLoadedFlips >= 2
                || renderedFlips >= 2
                || serverActiveFlips >= 2
                || holderFlips >= 2
                || ticketFlips >= 2
                || serverStateFlips >= 2;
        if (flicker) {
            flickerPositionCount++;
        }

        ClientScanSample lastClient = clientSamples.isEmpty()
                ? null
                : clientSamples.get(clientSamples.size() - 1);
        ServerScanSample lastServer = serverSamples.isEmpty()
                ? null
                : serverSamples.get(serverSamples.size() - 1);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE offsetSections=+{} targetY={} clientSamples={} serverSamples={} "
                        + "clientLoadedFlips={} clientUnloadFlips={} renderedFlips={} serverLoadedFlips={} "
                        + "serverUnloadFlips={} serverActiveFlips={} holderFlips={} ticketFlips={} "
                        + "serverStateFlips={} lastCameraSection={} lastCameraChunkLoaded={} "
                        + "lastRenderedSections={} lastPlayerSection={} lastServerCameraSection={} "
                        + "lastServerLoaded={} lastServerActive={} lastHolder={} lastCameraTickets={} "
                        + "status={} failure={}",
                probe.target.offsetSections(),
                formatDecimal(probe.target.y()),
                clientSamples.size(),
                serverSamples.size(),
                clientLoadedFlips,
                clientUnloadFlips,
                renderedFlips,
                serverLoadedFlips,
                serverUnloadFlips,
                serverActiveFlips,
                holderFlips,
                ticketFlips,
                serverStateFlips,
                lastClient == null ? "unavailable" : sectionLong(lastClient.cameraSection()),
                lastClient != null && lastClient.cameraChunkLoaded(),
                lastClient == null ? "unavailable" : lastClient.renderedSections(),
                lastClient == null ? "unavailable" : sectionLong(lastClient.playerSection()),
                lastServer == null ? "unavailable" : sectionLong(lastServer.cameraSection()),
                lastServer != null && lastServer.loaded(),
                lastServer != null && lastServer.active(),
                lastServer == null ? "unavailable" : lastServer.holder(),
                lastServer == null ? "unavailable" : lastServer.tickets(),
                flicker ? "FLICKER" : "STABLE",
                fatalFlicker);

        if (fatalFlicker) {
            addFailure("static vertical position offsetSections=+" + probe.target.offsetSections()
                    + " targetY=" + formatDecimal(probe.target.y()) + " unloaded after being loaded: "
                    + "clientUnloadFlips=" + clientUnloadFlips
                    + " serverUnloadFlips=" + serverUnloadFlips
                    + " clientLoadedFlips=" + clientLoadedFlips
                    + " serverLoadedFlips=" + serverLoadedFlips);
        } else if (flicker) {
            addWarning("static vertical position offsetSections=+" + probe.target.offsetSections()
                    + " targetY=" + formatDecimal(probe.target.y()) + " reported non-fatal churn: "
                    + "renderedFlips=" + renderedFlips
                    + " serverActiveFlips=" + serverActiveFlips
                    + " holderFlips=" + holderFlips
                    + " ticketFlips=" + ticketFlips
                    + " serverStateFlips=" + serverStateFlips);
        }

        int viewDistance = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int targetOffsetFromPlayer = probe.target.sectionY() - playerSectionY;
        if (FreeCamera.isActive()
                && Math.abs(targetOffsetFromPlayer) > viewDistance) {
            if (serverSamples.isEmpty()) {
                addFailure("freecam assertion had no server samples at offsetSections="
                        + probe.target.offsetSections());
                return;
            }

            for (ServerScanSample sample : serverSamples) {
                if (!sample.loaded()
                        && !sample.active()
                        && !sample.holderPresent()
                        && sample.tickets() == 0) {
                    continue;
                }

                addFailure("freecam allocated server section state outside player view distance:"
                        + " offsetSections=" + probe.target.offsetSections()
                        + " viewDistance=" + viewDistance
                        + " sample=" + sample.sampleIndex()
                        + " section=" + sectionLong(sample.cameraSection())
                        + " loaded=" + sample.loaded()
                        + " active=" + sample.active()
                        + " holder=" + sample.holderPresent()
                        + " holderStatus=" + sample.holderStatus()
                        + " tickets=" + sample.tickets());
                return;
            }
        }
    }

    private static void startBoundarySettle(Minecraft mc) {
        if (!ensureFreecamActive(mc, "BOUNDARY_SETTLE_START")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        int minSection = mc.level.getMinSection();
        int maxSection = mc.level.getMaxSection();
        int boundarySectionY = Math.max(
                minSection + 1,
                Math.min(maxSection - 1, baselineCameraSection.y() + 1));
        boundaryY = boundarySectionY * SECTION_BLOCKS;
        double minY = mc.level.getMinBuildHeight();
        double maxY = mc.level.getMaxBuildHeight() - 1.0D;
        boundaryY = Math.max(minY + 1.0D, Math.min(maxY - 1.0D, boundaryY));
        boundaryLowerY = boundaryY - 0.5D;
        boundaryUpperY = boundaryY + 0.5D;
        boundaryTicks = 0;
        boundaryFlips = 0;
        BOUNDARY_CLIENT_SAMPLES.clear();
        BOUNDARY_SERVER_SAMPLES.clear();
        applyBoundaryCamera(mc, 0);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE BOUNDARY SETTLE boundaryY={} lowerY={} upperY={} settleTicks={} "
                        + "oscillationTicks={} cameraPos={}",
                formatDecimal(boundaryY),
                formatDecimal(boundaryLowerY),
                formatDecimal(boundaryUpperY),
                BOUNDARY_SETTLE_TICKS,
                BOUNDARY_OSCILLATION_TICKS,
                vec(FreeCamera.getPosition()));
        stage = Stage.BOUNDARY_SETTLE;
        stageTicks = 0;
    }

    private static void startBoundaryOscillation(Minecraft mc) {
        if (!ensureFreecamActive(mc, "BOUNDARY_OSCILLATION_START")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        BOUNDARY_CLIENT_SAMPLES.clear();
        BOUNDARY_SERVER_SAMPLES.clear();
        boundaryTicks = 0;
        applyBoundaryCamera(mc, boundaryTicks);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE BOUNDARY START boundaryY={} lowerY={} upperY={} ticks={} sampleEveryTicks={}",
                formatDecimal(boundaryY),
                formatDecimal(boundaryLowerY),
                formatDecimal(boundaryUpperY),
                BOUNDARY_OSCILLATION_TICKS,
                BOUNDARY_SAMPLE_INTERVAL);
        stage = Stage.BOUNDARY_OSCILLATION;
        stageTicks = 0;
    }

    private static void tickBoundaryOscillation(Minecraft mc) {
        trackSanity(mc);
        if (!ensureFreecamActive(mc, "BOUNDARY_OSCILLATION_TICK")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        boundaryTicks++;
        applyBoundaryCamera(mc, boundaryTicks);
        takeBoundaryClientSample(mc, boundaryTicks);
        if (boundaryTicks % BOUNDARY_SAMPLE_INTERVAL == 0) {
            scheduleBoundaryServerSample(mc, boundaryTicks);
        }

        if (boundaryTicks >= BOUNDARY_OSCILLATION_TICKS) {
            evaluateBoundaryOscillation(mc);
            startContinuousWarmup(mc);
        }
    }

    private static void applyBoundaryCamera(Minecraft mc, int tick) {
        double y = tick % 2 == 0 ? boundaryLowerY : boundaryUpperY;
        applyVerticalCamera(mc, y);
    }

    private static void takeBoundaryClientSample(Minecraft mc, int sampleIndex) {
        Vec3 cameraPos = currentCameraPos(mc);
        SectionPos cameraSection = SectionPos.of(cameraPos);
        boolean cameraChunkLoaded = isClientChunkLoaded(mc, cameraSection);
        int renderedSections = mc.levelRenderer.countRenderedSections();
        BOUNDARY_CLIENT_SAMPLES.add(new ClientScanSample(
                sampleIndex,
                0,
                cameraSection.asLong(),
                cameraChunkLoaded,
                renderedSections,
                SectionPos.of(mc.player.blockPosition()).asLong()));

        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE_BOUNDARY_CLIENT tick={} cameraY={} cameraSection={} cameraChunkLoaded={} "
                        + "renderedSections={}",
                sampleIndex,
                formatDecimal(cameraPos.y),
                section(cameraSection),
                cameraChunkLoaded,
                renderedSections);
    }

    private static void scheduleBoundaryServerSample(Minecraft mc, int sampleIndex) {
        MinecraftServer server = mc.getSingleplayerServer();
        SectionPos cameraSection = SectionPos.of(currentCameraPos(mc));
        if (server == null) {
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] EDGE_BOUNDARY_SERVER tick={} available=false reason=no-integrated-server",
                    sampleIndex);
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        server.execute(() -> logBoundaryServerSample(server, dimension, sampleIndex, cameraSection));
    }

    private static void logBoundaryServerSample(
            MinecraftServer server,
            ResourceKey<Level> dimension,
            int sampleIndex,
            SectionPos cameraSection) {
        try {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE_BOUNDARY_SERVER tick={} available=false reason=dimension-not-loaded",
                        sampleIndex);
                return;
            }

            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE_BOUNDARY_SERVER tick={} available=false reason=runtime-unavailable",
                        sampleIndex);
                return;
            }

            CameraSectionSnapshot state = snapshotCameraSection(runtime, cameraSection);
            BOUNDARY_SERVER_SAMPLES.add(new ServerScanSample(
                    sampleIndex,
                    0,
                    cameraSection.asLong(),
                    state.loaded(),
                    state.active(),
                    state.holderPresent(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.holderReferences(),
                    state.tickets()));
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] EDGE_BOUNDARY_SERVER tick={} cameraSection={} cameraSectionLoaded={} "
                            + "cameraSectionActive={} cameraHolderStatus={} cameraHolderTicket={} "
                            + "cameraTickets={}",
                    sampleIndex,
                    section(cameraSection),
                    state.loaded(),
                    state.active(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.tickets());
        } catch (RuntimeException exception) {
            addFailure("server boundary sample failed at tick " + sampleIndex + ": " + exception);
            MaxYMod.LOGGER.error("[MaxYAutoTest] server boundary sample failed at tick {}", sampleIndex, exception);
        }
    }

    private static void evaluateBoundaryOscillation(Minecraft mc) {
        List<ClientScanSample> clientSamples = snapshot(BOUNDARY_CLIENT_SAMPLES);
        List<ServerScanSample> serverSamples = snapshot(BOUNDARY_SERVER_SAMPLES);
        serverSamples.sort(Comparator.comparingInt(ServerScanSample::sampleIndex));

        Map<Long, SectionFlipState> clientStates = new HashMap<>();
        int clientLoadedTransitions = 0;
        int boundaryRenderedFlips = 0;
        long lastClientSection = 0L;
        int lastRendered = -1;
        boolean hasLastClient = false;
        for (ClientScanSample sample : clientSamples) {
            SectionFlipState state = clientStates.computeIfAbsent(sample.cameraSection(), ignored -> new SectionFlipState());
            if (state.hasLast && state.lastLoaded != sample.cameraChunkLoaded()) {
                state.transitions++;
                clientLoadedTransitions++;
            }
            state.hasLast = true;
            state.lastLoaded = sample.cameraChunkLoaded();

            if (hasLastClient
                    && sample.cameraSection() == lastClientSection
                    && sample.renderedSections() != lastRendered) {
                boundaryRenderedFlips++;
            }
            hasLastClient = true;
            lastClientSection = sample.cameraSection();
            lastRendered = sample.renderedSections();
        }

        Map<Long, String> lastServerStates = new HashMap<>();
        Map<Long, Integer> serverTransitions = new HashMap<>();
        Map<Long, Integer> serverLoadedTransitions = new HashMap<>();
        Map<Long, Boolean> lastServerLoaded = new HashMap<>();
        int serverStateTransitions = 0;
        int serverLoadedTransitionCount = 0;
        for (ServerScanSample sample : serverSamples) {
            String previous = lastServerStates.put(sample.cameraSection(), sample.stateKey());
            if (previous != null && !previous.equals(sample.stateKey())) {
                serverStateTransitions++;
                serverTransitions.merge(sample.cameraSection(), 1, Integer::sum);
            }
            Boolean previousLoaded = lastServerLoaded.put(sample.cameraSection(), sample.loaded());
            if (previousLoaded != null && previousLoaded != sample.loaded()) {
                serverLoadedTransitionCount++;
                serverLoadedTransitions.merge(sample.cameraSection(), 1, Integer::sum);
            }
        }

        boundaryFlips = clientLoadedTransitions + serverLoadedTransitionCount;
        verticalCameraSectionFlips += clientLoadedTransitions;
        verticalRenderedFlips += boundaryRenderedFlips;
        verticalServerFlips += serverStateTransitions;

        boolean fatal = false;
        for (Map.Entry<Long, SectionFlipState> entry : clientStates.entrySet()) {
            int transitions = entry.getValue().transitions;
            if (transitions > 0) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] EDGE BOUNDARY SECTION source=client section={} loadedTransitions={} status={}",
                        sectionLong(entry.getKey()),
                        transitions,
                        transitions >= BOUNDARY_FAILURE_TRANSITIONS ? "FLICKER" : "CHURN");
            }
            if (transitions >= BOUNDARY_FAILURE_TRANSITIONS) {
                fatal = true;
                addFailure("boundary oscillation client section " + sectionLong(entry.getKey())
                        + " loaded flipped " + transitions + " times");
            }
        }
        for (Map.Entry<Long, Integer> entry : serverTransitions.entrySet()) {
            int loadedTransitions = serverLoadedTransitions.getOrDefault(entry.getKey(), 0);
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] EDGE BOUNDARY SECTION source=server section={} loadedTransitions={} "
                            + "stateTransitions={} status={}",
                    sectionLong(entry.getKey()),
                    loadedTransitions,
                    entry.getValue(),
                    entry.getValue() >= BOUNDARY_FAILURE_TRANSITIONS ? "FLICKER" : "CHURN");
            if (entry.getValue() >= BOUNDARY_FAILURE_TRANSITIONS) {
                fatal = true;
                addFailure("boundary oscillation server section " + sectionLong(entry.getKey())
                        + " state flipped " + entry.getValue() + " times");
            }
        }
        for (Map.Entry<Long, Integer> entry : serverLoadedTransitions.entrySet()) {
            if (entry.getValue() >= BOUNDARY_FAILURE_TRANSITIONS) {
                fatal = true;
                addFailure("boundary oscillation server section " + sectionLong(entry.getKey())
                        + " loaded flipped " + entry.getValue() + " times");
            }
        }

        if (clientLoadedTransitions > 0 || serverStateTransitions > 0 || boundaryRenderedFlips > 0) {
            churnWarnings++;
        }
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] EDGE BOUNDARY SUMMARY boundaryY={} ticks={} clientSamples={} serverSamples={} "
                        + "clientSections={} serverSections={} clientLoadedTransitions={} "
                        + "serverLoadedTransitions={} serverStateTransitions={} renderedFlips={} "
                        + "boundaryFlips={} status={} failure={}",
                formatDecimal(boundaryY),
                boundaryTicks,
                clientSamples.size(),
                serverSamples.size(),
                clientStates.size(),
                serverTransitions.size(),
                clientLoadedTransitions,
                serverLoadedTransitionCount,
                serverStateTransitions,
                boundaryRenderedFlips,
                boundaryFlips,
                fatal ? "FLICKER" : (clientLoadedTransitions > 0 ? "CHURN" : "STABLE"),
                fatal);
    }

    private static void startContinuousWarmup(Minecraft mc) {
        if (!ensureFreecamActive(mc, "CONTINUOUS_WARMUP_START")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        continuousStartY = VERTICAL_TARGETS.get(0).y();
        continuousEndY = VERTICAL_TARGETS.get(VERTICAL_TARGETS.size() - 1).y();
        continuousY = continuousStartY;
        applyVerticalCamera(mc, continuousY);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CHURN WARMUP startY={} endY={} cameraPos={} warmupTicks={}",
                formatDecimal(continuousStartY),
                formatDecimal(continuousEndY),
                vec(FreeCamera.getPosition()),
                CONTINUOUS_WARMUP_TICKS);
        stage = Stage.CONTINUOUS_WARMUP;
        stageTicks = 0;
    }

    private static void startContinuousScan(Minecraft mc) {
        CONTINUOUS_CLIENT_SAMPLES.clear();
        CONTINUOUS_SERVER_SAMPLES.clear();
        continuousTick = 0;
        continuousY = continuousStartY;
        continuousDirection = 1;
        continuousPass = 0;
        continuousDirectionChanges = 0;
        applyVerticalCamera(mc, continuousY);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CHURN DIRECTION pass=forward direction=+1 startY={} endY={} tickStepBlocks=1",
                formatDecimal(continuousStartY),
                formatDecimal(continuousEndY));
        stage = Stage.CONTINUOUS;
        stageTicks = 0;
    }

    private static void tickContinuousScan(Minecraft mc) {
        trackSanity(mc);
        if (!ensureFreecamActive(mc, "CONTINUOUS_SCAN_TICK")) {
            stage = Stage.DONE;
            finish(mc);
            return;
        }

        continuousTick++;
        applyVerticalCamera(mc, continuousY);
        sampleContinuousClient(mc, continuousTick);
        if (continuousTick % CONTINUOUS_SERVER_SAMPLE_INTERVAL == 0) {
            scheduleContinuousServerSample(mc, continuousTick, continuousY);
        }

        if (continuousDirection > 0) {
            if (continuousY >= continuousEndY) {
                continuousDirection = -1;
                continuousPass = 1;
                continuousDirectionChanges++;
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] CHURN DIRECTION pass=reverse direction=-1 tick={} cameraY={}",
                        continuousTick,
                        formatDecimal(continuousY));
            } else {
                continuousY = Math.min(continuousEndY, continuousY + 1.0D);
            }
        } else if (continuousY <= continuousStartY) {
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] CHURN SCAN COMPLETE tick={} clientSamples={} serverSamples={} directionChanges={}",
                    continuousTick,
                    CONTINUOUS_CLIENT_SAMPLES.size(),
                    CONTINUOUS_SERVER_SAMPLES.size(),
                    continuousDirectionChanges);
            stage = Stage.CONTINUOUS_SETTLE;
            stageTicks = 0;
            return;
        } else {
            continuousY = Math.max(continuousStartY, continuousY - 1.0D);
        }
    }

    private static void sampleContinuousClient(Minecraft mc, int sampleIndex) {
        Vec3 cameraPos = FreeCamera.getPosition();
        SectionPos cameraSection = SectionPos.of(cameraPos);
        boolean cameraChunkLoaded = isClientChunkLoaded(mc, cameraSection);
        int renderedSections = mc.levelRenderer.countRenderedSections();
        CONTINUOUS_CLIENT_SAMPLES.add(new ClientScanSample(
                sampleIndex,
                0,
                cameraSection.asLong(),
                cameraChunkLoaded,
                renderedSections,
                SectionPos.of(mc.player.blockPosition()).asLong()));

        if (continuousTick % CONTINUOUS_LOG_INTERVAL == 0) {
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] CHURN_TICK tick={} pass={} direction={} cameraY={} cameraSection={} "
                            + "cameraChunkLoaded={} renderedSections={}",
                    sampleIndex,
                    continuousPass == 0 ? "forward" : "reverse",
                    continuousDirection,
                    formatDecimal(cameraPos.y),
                    section(cameraSection),
                    cameraChunkLoaded,
                    renderedSections);
        }
    }

    private static void scheduleContinuousServerSample(Minecraft mc, int tick, double cameraY) {
        MinecraftServer server = mc.getSingleplayerServer();
        SectionPos cameraSection = SectionPos.of(FreeCamera.getPosition());
        int pass = continuousPass;
        if (server == null) {
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] CHURN_SERVER tick={} pass={} cameraY={} available=false reason=no-integrated-server",
                    tick,
                    pass == 0 ? "forward" : "reverse",
                    formatDecimal(cameraY));
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        server.execute(() -> logContinuousServerSample(
                server,
                dimension,
                tick,
                pass,
                cameraY,
                cameraSection));
    }

    private static void logContinuousServerSample(
            MinecraftServer server,
            ResourceKey<Level> dimension,
            int tick,
            int pass,
            double cameraY,
            SectionPos cameraSection) {
        try {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] CHURN_SERVER tick={} pass={} cameraY={} available=false reason=dimension-not-loaded",
                        tick,
                        pass == 0 ? "forward" : "reverse",
                        formatDecimal(cameraY));
                return;
            }

            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] CHURN_SERVER tick={} pass={} cameraY={} available=false reason=runtime-unavailable",
                        tick,
                        pass == 0 ? "forward" : "reverse",
                        formatDecimal(cameraY));
                return;
            }

            CameraSectionSnapshot state = snapshotCameraSection(runtime, cameraSection);
            CONTINUOUS_SERVER_SAMPLES.add(new ServerScanSample(
                    tick,
                    pass,
                    cameraSection.asLong(),
                    state.loaded(),
                    state.active(),
                    state.holderPresent(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.holderReferences(),
                    state.tickets()));
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] CHURN_SERVER tick={} pass={} cameraY={} cameraSection={} "
                            + "cameraSectionLoaded={} cameraSectionActive={} cameraSectionHolder={} "
                            + "cameraHolderStatus={} cameraHolderTicket={} cameraHolderRefs={} cameraTickets={}",
                    tick,
                    pass == 0 ? "forward" : "reverse",
                    formatDecimal(cameraY),
                    section(cameraSection),
                    state.loaded(),
                    state.active(),
                    state.holderPresent(),
                    state.holderStatus(),
                    state.holderTicket(),
                    state.holderReferences(),
                    state.tickets());
        } catch (RuntimeException exception) {
            addFailure("server continuous sample failed at tick " + tick + ": " + exception);
            MaxYMod.LOGGER.error("[MaxYAutoTest] server continuous sample failed at tick {}", tick, exception);
        }
    }

    private static void evaluateContinuousScan(Minecraft mc) {
        List<ClientScanSample> clientSamples = snapshot(CONTINUOUS_CLIENT_SAMPLES);
        List<ServerScanSample> serverSamples = snapshot(CONTINUOUS_SERVER_SAMPLES);
        serverSamples.sort(Comparator.comparingInt(ServerScanSample::sampleIndex));

        Map<Long, SectionFlipState> clientStates = new HashMap<>();
        int sameSectionLoadedFlips = 0;
        int sameSectionRenderedFlips = 0;
        int crossSectionChanges = 0;
        for (int index = 1; index < clientSamples.size(); index++) {
            ClientScanSample previous = clientSamples.get(index - 1);
            ClientScanSample current = clientSamples.get(index);
            if (current.cameraSection() != previous.cameraSection()) {
                crossSectionChanges++;
                continue;
            }

            SectionFlipState state = clientStates.computeIfAbsent(current.cameraSection(), ignored -> new SectionFlipState());
            if (current.cameraChunkLoaded() != previous.cameraChunkLoaded()) {
                sameSectionLoadedFlips++;
                state.transitions++;
            }
            if (current.renderedSections() != previous.renderedSections()) {
                sameSectionRenderedFlips++;
            }
        }

        Map<Long, String> lastServerStates = new HashMap<>();
        Map<Long, Integer> serverTransitions = new HashMap<>();
        int sameSectionServerFlips = 0;
        int crossSectionServerChanges = 0;
        for (int index = 1; index < serverSamples.size(); index++) {
            ServerScanSample previous = serverSamples.get(index - 1);
            ServerScanSample current = serverSamples.get(index);
            if (current.cameraSection() != previous.cameraSection()) {
                crossSectionServerChanges++;
                continue;
            }
            if (!current.stateKey().equals(previous.stateKey())) {
                sameSectionServerFlips++;
                serverTransitions.merge(current.cameraSection(), 1, Integer::sum);
            }
            lastServerStates.put(current.cameraSection(), current.stateKey());
        }

        verticalCameraSectionFlips += sameSectionLoadedFlips;
        verticalRenderedFlips += sameSectionRenderedFlips;
        verticalServerFlips += sameSectionServerFlips;

        for (Map.Entry<Long, SectionFlipState> entry : clientStates.entrySet()) {
            if (entry.getValue().transitions > 0) {
                reportContinuousChurn(
                        "client-camera",
                        entry.getKey(),
                        entry.getValue().transitions,
                        -1);
            }
        }
        for (Map.Entry<Long, Integer> entry : serverTransitions.entrySet()) {
            if (entry.getValue() > 0) {
                reportContinuousChurn(
                        "server-camera",
                        entry.getKey(),
                        entry.getValue(),
                        -1);
            }
        }
        if (sameSectionRenderedFlips > 0) {
            churnWarnings++;
            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] CHURN FLIP source=client-rendered sections=multiple sameSectionRenderedFlips={} "
                            + "status=FLIP",
                    sameSectionRenderedFlips);
            addWarning("continuous vertical scan rendered section count flipped " + sameSectionRenderedFlips
                    + " times within the same camera section");
        }

        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CHURN SUMMARY clientSamples={} serverSamples={} continuousTicks={} "
                        + "directionChanges={} crossSectionChanges={} crossSectionServerChanges={} "
                        + "sameSectionLoadedFlips={} sameSectionRenderedFlips={} sameSectionServerFlips={} "
                        + "verticalCameraSectionFlips={} verticalRenderedFlips={} verticalServerFlips={} "
                        + "flickerPositions={} boundaryFlips={} churnWarnings={}",
                clientSamples.size(),
                serverSamples.size(),
                continuousTick,
                continuousDirectionChanges,
                crossSectionChanges,
                crossSectionServerChanges,
                sameSectionLoadedFlips,
                sameSectionRenderedFlips,
                sameSectionServerFlips,
                verticalCameraSectionFlips,
                verticalRenderedFlips,
                verticalServerFlips,
                flickerPositionCount,
                boundaryFlips,
                churnWarnings);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CHURN COMPLETE cameraPos={} freecam={}",
                vec(FreeCamera.getPosition()),
                FreeCamera.isActive());
    }

    private static void reportContinuousChurn(String source, long sectionPos, int transitions, int tick) {
        churnWarnings++;
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CHURN FLIP source={} tick={} section={} transitions={} status=FLIP",
                source,
                tick,
                sectionLong(sectionPos),
                transitions);
        addWarning("continuous vertical scan " + source + " section " + sectionLong(sectionPos)
                + " flipped " + transitions + " times within the same camera section");
    }

    private static void applyVerticalCamera(Minecraft mc, double y) {
        FreeCamera.setPositionForTest(new Vec3(scanCameraX, y, scanCameraZ));
    }

    private static void trackSanity(Minecraft mc) {
        double drift = mc.player.position().distanceTo(baselinePlayerPos);
        if (drift > maxClientPlayerDrift) {
            maxClientPlayerDrift = drift;
        }
    }

    private static boolean ensureFreecamActive(Minecraft mc, String state) {
        if (FreeCamera.isActive()) {
            return true;
        }

        MaxYMod.LOGGER.info("[MaxYAutoTest] SANITY freecamInactiveAt={} action=reactivate", state);
        FreeCamera.toggle(mc);
        if (!FreeCamera.isActive()) {
            addFailure("freecam could not be reactivated at " + state);
            return false;
        }
        return true;
    }

    private static void logPlayerDriftSanity() {
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] SANITY maxClientPlayerDrift={} tolerance={} informationalOnly=true",
                formatDecimal(maxClientPlayerDrift),
                formatDecimal(PLAYER_DRIFT_TOLERANCE));
    }

    private static void resetScanStats() {
        VERTICAL_TARGETS.clear();
        STATIC_PROBES.clear();
        BOUNDARY_CLIENT_SAMPLES.clear();
        BOUNDARY_SERVER_SAMPLES.clear();
        CONTINUOUS_CLIENT_SAMPLES.clear();
        CONTINUOUS_SERVER_SAMPLES.clear();
        staticScanIndex = 0;
        staticProbeTicks = 0;
        staticSampleIndex = 0;
        boundaryTicks = 0;
        boundaryFlips = 0;
        continuousTick = 0;
        continuousDirection = 1;
        continuousPass = 0;
        continuousDirectionChanges = 0;
        verticalCameraSectionFlips = 0;
        verticalRenderedFlips = 0;
        verticalServerFlips = 0;
        flickerPositionCount = 0;
        churnWarnings = 0;
    }

    private static CameraSectionSnapshot snapshotCameraSection(SectionRuntime runtime, SectionPos cameraSection) {
        long cameraSectionPos = cameraSection.asLong();
        SectionHolder holder = runtime.getSectionHolder(cameraSectionPos);
        return new CameraSectionSnapshot(
                runtime.isSectionLoaded(cameraSectionPos),
                runtime.isActive(cameraSectionPos),
                holder != null,
                holder == null ? "absent" : holder.getFullStatus().name(),
                holder == null ? -1 : holder.getTicketLevel(),
                holder == null ? -1 : holder.getReferenceCount(),
                runtime.getTicketCount(cameraSectionPos));
    }

    private static double currentCameraError(Minecraft mc) {
        if (!FreeCamera.isActive()) {
            return 0.0D;
        }

        double cameraError = currentCameraPos(mc).distanceTo(FreeCamera.getPosition());
        if (cameraError > maxCameraError) {
            maxCameraError = cameraError;
        }
        return cameraError;
    }

    private static int countClientLoadedChanges(List<ClientScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index).cameraChunkLoaded() != samples.get(index - 1).cameraChunkLoaded()) {
                changes++;
            }
        }
        return changes;
    }

    private static int countClientUnloads(List<ClientScanSample> samples) {
        int unloads = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index - 1).cameraChunkLoaded() && !samples.get(index).cameraChunkLoaded()) {
                unloads++;
            }
        }
        return unloads;
    }

    private static int countClientRenderedChanges(List<ClientScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index).renderedSections() != samples.get(index - 1).renderedSections()) {
                changes++;
            }
        }
        return changes;
    }

    private static int countServerLoadedChanges(List<ServerScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index).loaded() != samples.get(index - 1).loaded()) {
                changes++;
            }
        }
        return changes;
    }

    private static int countServerUnloads(List<ServerScanSample> samples) {
        int unloads = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index - 1).loaded() && !samples.get(index).loaded()) {
                unloads++;
            }
        }
        return unloads;
    }

    private static int countServerActiveChanges(List<ServerScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index).active() != samples.get(index - 1).active()) {
                changes++;
            }
        }
        return changes;
    }

    private static int countServerHolderChanges(List<ServerScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (!samples.get(index).holder().equals(samples.get(index - 1).holder())) {
                changes++;
            }
        }
        return changes;
    }

    private static int countServerTicketChanges(List<ServerScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (samples.get(index).tickets() != samples.get(index - 1).tickets()) {
                changes++;
            }
        }
        return changes;
    }

    private static int countServerStateChanges(List<ServerScanSample> samples) {
        int changes = 0;
        for (int index = 1; index < samples.size(); index++) {
            if (!samples.get(index).stateKey().equals(samples.get(index - 1).stateKey())) {
                changes++;
            }
        }
        return changes;
    }

    private static void takeClientSample(Minecraft mc, String state) {
        Vec3 playerPos = mc.player.position();
        Vec3 cameraPos = currentCameraPos(mc);
        SectionPos playerSection = SectionPos.of(mc.player.blockPosition());
        SectionPos cameraSection = SectionPos.of(cameraPos);
        double cameraError = FreeCamera.isActive() ? cameraPos.distanceTo(FreeCamera.getPosition()) : 0.0D;
        if (cameraError > maxCameraError) {
            maxCameraError = cameraError;
        }
        if (FreeCamera.isActive() && cameraError > 1.0D) {
            addFailure("render camera is far from the free camera target at " + state
                    + ": error=" + formatDecimal(cameraError));
        } else if (FreeCamera.isActive() && cameraError > CAMERA_ERROR_TOLERANCE) {
            addWarning("render camera lags the free camera target at " + state
                    + ": error=" + formatDecimal(cameraError));
        }

        boolean playerChunkLoaded = isClientChunkLoaded(mc, playerSection);
        boolean cameraChunkLoaded = isClientChunkLoaded(mc, cameraSection);
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] CLIENT state={} runTick={} levelTick={} freecam={} playerSection={} cameraSection={} "
                        + "playerPos={} cameraPos={} cameraTarget={} cameraError={} loadedChunks={} totalSections={} "
                        + "renderedSections={} playerChunkLoaded={} cameraChunkLoaded={} maxPlayerDrift={}",
                state,
                runTicks,
                mc.level.getGameTime(),
                FreeCamera.isActive(),
                section(playerSection),
                section(cameraSection),
                vec(playerPos),
                vec(cameraPos),
                vec(FreeCamera.getPosition()),
                formatDecimal(cameraError),
                mc.level.getChunkSource().getLoadedChunksCount(),
                (int) mc.levelRenderer.getTotalSections(),
                mc.levelRenderer.countRenderedSections(),
                playerChunkLoaded,
                cameraChunkLoaded,
                formatDecimal(maxClientPlayerDrift));
    }

    private static void scheduleServerSample(Minecraft mc, String state) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            MaxYMod.LOGGER.info("[MaxYAutoTest] SERVER state={} available=false reason=no-integrated-server", state);
            return;
        }

        ResourceKey<Level> dimension = mc.level.dimension();
        UUID playerId = mc.player.getUUID();
        int runTick = runTicks;
        long levelTick = mc.level.getGameTime();
        SectionPos playerSection = SectionPos.of(mc.player.blockPosition());
        SectionPos cameraSection = SectionPos.of(currentCameraPos(mc));

        server.execute(() -> logServerSample(
                mc,
                server,
                dimension,
                playerId,
                state,
                runTick,
                levelTick,
                playerSection,
                cameraSection));
    }

    private static void logServerSample(
            Minecraft mc,
            MinecraftServer server,
            ResourceKey<Level> dimension,
            UUID playerId,
            String state,
            int runTick,
            long levelTick,
            SectionPos playerSection,
            SectionPos cameraSection) {
        try {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] SERVER state={} available=false reason=dimension-not-loaded dimension={}",
                        state,
                        dimension.location());
                return;
            }

            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYAutoTest] SERVER state={} available=false reason=runtime-unavailable dimension={}",
                        state,
                        dimension.location());
                return;
            }

            SectionRuntime.SectionStats stats = runtime.snapshot();
            long cameraSectionPos = cameraSection.asLong();
            boolean cameraSectionLoaded = runtime.isSectionLoaded(cameraSectionPos);
            boolean cameraSectionActive = runtime.isActive(cameraSectionPos);
            SectionHolder holder = runtime.getSectionHolder(cameraSectionPos);
            int cameraTickets = runtime.getTicketCount(cameraSectionPos);
            String holderStatus = holder == null ? "absent" : holder.getFullStatus().name();
            int holderTicket = holder == null ? -1 : holder.getTicketLevel();
            int holderReferences = holder == null ? -1 : holder.getReferenceCount();

            if ("BASELINE".equals(state) && (!cameraSectionLoaded || !cameraSectionActive)) {
                addFailure("baseline player section is not loaded/active at " + section(cameraSection)
                        + ": loaded=" + cameraSectionLoaded
                        + " active=" + cameraSectionActive
                        + " holder=" + (holder != null)
                        + " tickets=" + cameraTickets);
            }

            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            Vec3 playerPos = player == null ? null : player.position();
            double serverPlayerDrift = -1.0D;
            if (playerPos != null) {
                if ("BASELINE".equals(state) || baselineServerPlayerPos == null) {
                    baselineServerPlayerPos = playerPos;
                }
                serverPlayerDrift = playerPos.distanceTo(baselineServerPlayerPos);
                if (serverPlayerDrift > maxServerPlayerDrift) {
                    maxServerPlayerDrift = serverPlayerDrift;
                }
            }

            List<String> problems = runtime.verify();
            lastVerifyProblems = problems.size();
            if ("BASELINE".equals(state)) {
                baselineVerifyProblems = lastVerifyProblems;
            }
            if (problems.size() > maxVerifyProblems) {
                maxVerifyProblems = problems.size();
            }
            if (!problems.isEmpty() && firstVerifyProblem.isEmpty()) {
                firstVerifyProblem = problems.get(0);
            }
            if (!problems.isEmpty() && !verifyWarningLogged) {
                verifyWarningLogged = true;
                addWarning("server verify reported " + problems.size() + " problem(s) at " + state
                        + "; first=" + problems.get(0));
            }

            MaxYMod.LOGGER.info(
                    "[MaxYAutoTest] SERVER state={} clientRunTick={} levelTick={} serverTick={} dimension={} "
                            + "columns={} activeSections={} holders={} visibleHolders={} pendingUnloads={} "
                            + "storeSections={} storeChunks={} players={} forcedViews={} tickets={} "
                            + "playerSection={} cameraSection={} cameraSectionLoaded={} cameraSectionActive={} "
                            + "cameraSectionHolder={} cameraHolderStatus={} cameraHolderTicket={} cameraHolderRefs={} "
                            + "cameraTickets={} serverPlayerPos={} serverPlayerDrift={} sectionTickMs={} "
                            + "verifyProblems={} firstProblem={}",
                    state,
                    runTick,
                    levelTick,
                    server.getTickCount(),
                    dimension.location(),
                    stats.columns(),
                    stats.activeSections(),
                    stats.holders(),
                    stats.visibleHolders(),
                    stats.pendingUnloads(),
                    stats.storeSections(),
                    stats.storeChunks(),
                    stats.players(),
                    stats.forcedViews(),
                    stats.tickets(),
                    section(playerSection),
                    section(cameraSection),
                    cameraSectionLoaded,
                    cameraSectionActive,
                    holder != null,
                    holderStatus,
                    holderTicket,
                    holderReferences,
                    cameraTickets,
                    vec(playerPos),
                    formatDecimal(serverPlayerDrift),
                    formatDecimal(stats.lastTickNanos() / 1_000_000.0D),
                    lastVerifyProblems,
                    firstVerifyProblem.isEmpty() ? "none" : firstVerifyProblem);
        } catch (RuntimeException exception) {
            addFailure("server sample failed at " + state + ": " + exception);
            MaxYMod.LOGGER.error("[MaxYAutoTest] server sample failed at {}", state, exception);
        }
    }

    private static void finish(Minecraft mc) {
        if (finalizationScheduled) {
            return;
        }

        finalizationScheduled = true;
        finalizationFallbackTicks = 0;
        MinecraftServer server = mc.getSingleplayerServer();
        if (server != null && server.isRunning()) {
            server.execute(() -> finalizeRun(mc));
        } else {
            finalizeRun(mc);
        }
    }

    private static void tickFinalizationFallback(Minecraft mc) {
        if (!finalizationScheduled || COMPLETED.get()) {
            return;
        }

        finalizationFallbackTicks++;
        if (finalizationFallbackTicks >= FINALIZATION_FALLBACK_TICKS) {
            addWarning("server finalization did not run within " + FINALIZATION_FALLBACK_TICKS
                    + " client ticks; completing from the client thread");
            finalizeRun(mc);
        }
    }

    private static void finalizeRun(Minecraft mc) {
        logFinalResult(mc);
        if (!COMPLETED.compareAndSet(false, true)) {
            return;
        }

        MaxYMod.LOGGER.info("[MaxYAutoTest] COMPLETE");
        mc.execute(mc::stop);
    }

    private static void logFinalResult(Minecraft mc) {
        if (!RESULT_LOGGED.compareAndSet(false, true)) {
            return;
        }

        List<String> failureSnapshot = snapshot(FAILURES);
        List<String> warningSnapshot = snapshot(WARNINGS);
        String status;
        if (!failureSnapshot.isEmpty()) {
            status = "FAIL";
        } else if (!warningSnapshot.isEmpty()) {
            status = "PASS_WITH_WARNINGS";
        } else {
            status = "PASS";
        }

        double restoreDrift = mc.player == null ? -1.0D : mc.player.position().distanceTo(baselinePlayerPos);
        int finalLoadedChunks = mc.level == null ? -1 : mc.level.getChunkSource().getLoadedChunksCount();
        int finalTotalSections = mc.level == null ? -1 : (int) mc.levelRenderer.getTotalSections();
        MaxYMod.LOGGER.info(
                "[MaxYAutoTest] RESULT status={} failures={} warnings={} maxClientPlayerDrift={} maxCameraError={} "
                        + "maxServerPlayerDrift={} restoreDrift={} baselineLoadedChunks={} finalLoadedChunks={} "
                        + "baselineTotalSections={} finalTotalSections={} baselinePlayerSection={} "
                        + "baselineCameraSection={} baselineVerifyProblems={} verifyProblems={} maxVerifyProblems={} "
                        + "firstVerifyProblem={} freecamActive={} verticalCameraSectionFlips={} "
                        + "verticalRenderedFlips={} verticalServerFlips={} flickerPositions={} boundaryFlips={} "
                        + "churnWarnings={}",
                status,
                failureSnapshot.size(),
                warningSnapshot.size(),
                formatDecimal(maxClientPlayerDrift),
                formatDecimal(maxCameraError),
                formatDecimal(maxServerPlayerDrift),
                formatDecimal(restoreDrift),
                baselineLoadedChunks,
                finalLoadedChunks,
                baselineTotalSections,
                finalTotalSections,
                section(baselinePlayerSection),
                section(baselineCameraSection),
                baselineVerifyProblems,
                lastVerifyProblems,
                maxVerifyProblems,
                firstVerifyProblem.isEmpty() ? "none" : firstVerifyProblem,
                FreeCamera.isActive(),
                verticalCameraSectionFlips,
                verticalRenderedFlips,
                verticalServerFlips,
                flickerPositionCount,
                boundaryFlips,
                churnWarnings);
    }

    private static <T> List<T> snapshot(List<T> values) {
        synchronized (values) {
            return new ArrayList<>(values);
        }
    }

    private static void addFailure(String message) {
        FAILURES.add(message);
        MaxYMod.LOGGER.info("[MaxYAutoTest] FAILURE {}", message);
    }

    private static void addWarning(String message) {
        WARNINGS.add(message);
        MaxYMod.LOGGER.info("[MaxYAutoTest] WARNING {}", message);
    }

    private static Vec3 currentCameraPos(Minecraft mc) {
        return mc.gameRenderer.getMainCamera().getPosition();
    }

    private static boolean isClientChunkLoaded(Minecraft mc, SectionPos section) {
        LevelChunk chunk = mc.level.getChunkSource().getChunk(section.x(), section.z(), false);
        return chunk != null;
    }

    private static String verticalOffsets() {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < VERTICAL_SECTION_OFFSETS.length; index++) {
            if (index > 0) {
                builder.append(',');
            }
            builder.append(VERTICAL_SECTION_OFFSETS[index]);
        }
        return builder.toString();
    }

    private static String section(SectionPos value) {
        return value.x() + "/" + value.y() + "/" + value.z();
    }

    private static String sectionLong(long value) {
        return SectionPos.x(value) + "/" + SectionPos.y(value) + "/" + SectionPos.z(value);
    }

    private static String vec(Vec3 value) {
        if (value == null) {
            return "unavailable";
        }

        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f", value.x, value.y, value.z);
    }

    private static String formatDecimal(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private record VerticalTarget(int offsetSections, int sectionY, double y, boolean clamped) {
    }

    private record ClientScanSample(
            int sampleIndex,
            int offsetSections,
            long cameraSection,
            boolean cameraChunkLoaded,
            int renderedSections,
            long playerSection) {
    }

    private record ServerScanSample(
            int sampleIndex,
            int offsetSections,
            long cameraSection,
            boolean loaded,
            boolean active,
            boolean holderPresent,
            String holderStatus,
            int holderTicket,
            int holderReferences,
            int tickets) {
        String holder() {
            return this.holderPresent ? this.holderStatus : "absent";
        }

        String stateKey() {
            return this.loaded + "/" + this.active + "/" + holder();
        }
    }

    private record CameraSectionSnapshot(
            boolean loaded,
            boolean active,
            boolean holderPresent,
            String holderStatus,
            int holderTicket,
            int holderReferences,
            int tickets) {
    }

    private static final class StaticProbe {
        private final VerticalTarget target;
        private final List<ClientScanSample> clientSamples = new ArrayList<>();
        private final List<ServerScanSample> serverSamples = Collections.synchronizedList(new ArrayList<>());

        private StaticProbe(VerticalTarget target) {
            this.target = target;
        }
    }

    private static final class SectionFlipState {
        private boolean hasLast;
        private boolean lastLoaded;
        private int transitions;
    }

    private enum Stage {
        WAIT_WORLD,
        FREECAM_STATIC,
        STATIC_SCAN,
        BOUNDARY_SETTLE,
        BOUNDARY_OSCILLATION,
        CONTINUOUS_WARMUP,
        CONTINUOUS,
        CONTINUOUS_SETTLE,
        RESTORE,
        IDLE,
        LIGHT_ONLY,
        DONE
    }
}
