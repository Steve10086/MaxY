package com.maxy.client;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.debug.SectionBenchmarkRecorder;
import com.maxy.section.SectionRuntime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * H3b test-only movement benchmark. Drives a real integrated-server {@link ServerPlayer} with
 * {@link ServerPlayer#teleportTo} and samples per-server-tick work. Disabled unless
 * {@code -Dmaxy.autotest.movement=true}.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class MaxYMovementBenchmark {
    private static final boolean ENABLED = Boolean.getBoolean("maxy.autotest.movement");
    private static final int WORLD_STABLE_TICKS = 40;
    private static final int SCENARIO_GAP_TICKS = 40;
    private static final int RESTORE_TICKS = 40;
    private static final int STATIC_TICKS = 120;
    private static final int DRAIN_TICKS = 120;
    private static final int SETTLE_STABLE_TICKS = 80;
    private static final int SETTLE_MIN_TICKS = 40;
    private static final int SETTLE_MAX_TICKS = 4000;
    private static final double STEP_BLOCKS = 4.0D;
    private static final double VERTICAL_RANGE_BLOCKS = 640.0D;
    private static final double HORIZONTAL_RANGE_BLOCKS = 480.0D;

    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("view3/static", 3, Path.STATIC),
            new Scenario("view18/static", 18, Path.STATIC),
            new Scenario("view3/vertical", 3, Path.VERTICAL),
            new Scenario("view3/horizontal", 3, Path.HORIZONTAL),
            new Scenario("view5/vertical", 5, Path.VERTICAL),
            new Scenario("view5/horizontal", 5, Path.HORIZONTAL),
            new Scenario("view18/vertical", 18, Path.VERTICAL),
            new Scenario("view18/horizontal", 18, Path.HORIZONTAL));

    private static Stage stage = Stage.WAIT_WORLD;
    private static int stageTicks;
    private static int stableWorldTicks;
    private static int scenarioIndex;
    private static boolean optionsConfigured;
    private static boolean initialTeleportDispatched;
    private static Vec3 initialTarget;
    private static Vec3 baselinePos = Vec3.ZERO;
    private static Scenario currentScenario;
    private static Vec3 scenarioStart = Vec3.ZERO;
    private static volatile boolean serverPrepared;
    private static volatile boolean prepareFailed;
    private static boolean restoreApplied;
    private static boolean completed;

    private static boolean settleArmed;
    private static boolean settleTimedOut;
    private static boolean settleFlushDone;
    private static int settleElapsed;
    private static int settleStableTicks;
    private static int settleLastColumns = -1;
    private static int settleLastHolders = -1;
    private static int settleLastTickets = -1;
    private static String settleLabel = "";
    private static ServerLevel settleLevel;
    private static volatile boolean settleFinished;

    private static boolean planArmed;
    private static boolean planRunning;
    private static boolean planStopPending;
    private static int planElapsed;
    private static PlanSpec planSpec;
    private static ServerLevel planLevel;
    private static ServerPlayer planPlayer;
    private static volatile boolean planFinished;
    private static boolean drainArmed;
    private static int drainTicks;
    private static String drainLabel = "";

    private MaxYMovementBenchmark() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!ENABLED || stage == Stage.DONE) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.options != null && !optionsConfigured) {
            mc.options.pauseOnLostFocus = false;
            optionsConfigured = true;
        }

        if (mc.level == null || mc.player == null) {
            if (stage != Stage.WAIT_WORLD) {
                finish(mc, "FAILED", "level or player became unavailable during " + stage);
            }
            return;
        }

        try {
            tickStage(mc);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.error("[MaxYMovementBenchmark] harness exception during {}", stage, exception);
            finish(mc, "FAILED", "exception during " + stage + ": " + exception);
        }
    }

    private static void tickStage(Minecraft mc) {
        switch (stage) {
            case WAIT_WORLD -> tickWaitWorld(mc);
            case SETUP -> beginScenario(mc);
            case VIEW_SETTLE -> tickViewSettle(mc);
            case RUNNING -> {
                if (!planFinished) {
                    return;
                }

                stage = Stage.SCENARIO_GAP;
                stageTicks = 0;
            }
            case SCENARIO_GAP -> {
                stageTicks++;
                if (stageTicks < SCENARIO_GAP_TICKS) {
                    return;
                }

                scenarioIndex++;
                if (scenarioIndex >= SCENARIOS.size()) {
                    stage = Stage.RESTORE;
                    stageTicks = 0;
                    restoreApplied = false;
                } else {
                    stage = Stage.SETUP;
                }
            }
            case RESTORE -> tickRestore(mc);
            default -> {
            }
        }
    }

    private static void tickWaitWorld(Minecraft mc) {
        if (!initialTeleportDispatched) {
            initialTeleportDispatched = dispatchInitialTeleport(mc);
        }

        ResourceKey<Level> target = teleportDimension(mc);
        if (!mc.level.dimension().equals(target)) {
            stableWorldTicks = 0;
            return;
        }

        stableWorldTicks++;
        if (stableWorldTicks < WORLD_STABLE_TICKS) {
            return;
        }

        baselinePos = initialTarget != null ? initialTarget : mc.player.position();
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] WORLD_READY dimension={} playerPos={} baseline={} viewDistance={} "
                        + "requestedViewDistance={} scenarios={}",
                mc.level.dimension().location(),
                vec(mc.player.position()),
                vec(baselinePos),
                mc.options.getEffectiveRenderDistance(),
                mc.options.renderDistance().get(),
                SCENARIOS.size());
        stage = Stage.SETUP;
        stageTicks = 0;
    }

    private static void beginScenario(Minecraft mc) {
        currentScenario = SCENARIOS.get(scenarioIndex);
        applyView(mc, currentScenario.view());
        scenarioStart = switch (currentScenario.path()) {
            case STATIC -> baselinePos;
            case VERTICAL -> new Vec3(
                    baselinePos.x,
                    Math.max(mc.level.getMinBuildHeight() + 8.0D, baselinePos.y - 32.0D),
                    baselinePos.z);
            case HORIZONTAL -> new Vec3(
                    baselinePos.x,
                    Math.min(
                            mc.level.getMaxBuildHeight() - 8.0D,
                            Math.max(mc.level.getMinBuildHeight() + 8.0D, baselinePos.y - 32.0D)
                                    + VERTICAL_RANGE_BLOCKS),
                    baselinePos.z);
        };
        serverPrepared = false;
        prepareFailed = false;
        schedulePreparePlayer(mc, scenarioStart);
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] SCENARIO_START index={} label={} view={} path={} start={}",
                scenarioIndex,
                currentScenario.label(),
                currentScenario.view(),
                currentScenario.path(),
                vec(scenarioStart));
        stage = Stage.VIEW_SETTLE;
        stageTicks = 0;
    }

    private static void tickViewSettle(Minecraft mc) {
        if (!serverPrepared) {
            if (prepareFailed) {
                finish(mc, "FAILED", "failed to prepare server player for " + currentScenario.label());
            }
            return;
        }

        if (!settleFinished) {
            return;
        }

        PlanSpec spec = createPlanSpec(mc, currentScenario);
        if (spec == null) {
            finish(mc, "FAILED", "could not create plan for " + currentScenario.label());
            return;
        }

        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            finish(mc, "FAILED", "no integrated server");
            return;
        }

        UUID playerId = mc.player.getUUID();
        ResourceKey<Level> dimension = teleportDimension(mc);
        planFinished = false;
        server.execute(() -> armPlan(server, dimension, playerId, spec));
        stage = Stage.RUNNING;
        stageTicks = 0;
    }

    private static void tickRestore(Minecraft mc) {
        if (!restoreApplied) {
            restoreApplied = true;
            applyView(mc, 18);
            MinecraftServer server = mc.getSingleplayerServer();
            if (server != null) {
                UUID playerId = mc.player.getUUID();
                ResourceKey<Level> dimension = teleportDimension(mc);
                Vec3 restorePos = baselinePos;
                server.execute(() -> {
                    ServerLevel level = server.getLevel(dimension);
                    ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                    if (level != null && player != null) {
                        player.teleportTo(
                                level,
                                restorePos.x,
                                restorePos.y,
                                restorePos.z,
                                player.getYRot(),
                                player.getXRot());
                        player.setDeltaMovement(Vec3.ZERO);
                        MaxYMod.LOGGER.info(
                                "[MaxYMovementBenchmark] RESTORE dimension={} playerPos={} viewDistance={}",
                                dimension.location(),
                                vec(player.position()),
                                server.getPlayerList().getViewDistance());
                    }
                });
            }
            mc.options.save();
        }

        stageTicks++;
        if (stageTicks < RESTORE_TICKS) {
            return;
        }

        finish(mc, "OK", "completed " + SCENARIOS.size() + " scenarios");
    }

    private static void finish(Minecraft mc, String status, String reason) {
        if (completed) {
            return;
        }

        completed = true;
        stage = Stage.DONE;
        if ("OK".equals(status) && mc.options != null) {
            mc.options.renderDistance().set(18);
            mc.options.save();
        }
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] COMPLETE status={} scenarios={} reason={} playerPos={} viewDistance={}",
                status,
                SCENARIOS.size(),
                reason,
                vec(mc.player == null ? Vec3.ZERO : mc.player.position()),
                mc.options == null ? -1 : mc.options.getEffectiveRenderDistance());
    }

    private static void applyView(Minecraft mc, int view) {
        int previous = mc.options.renderDistance().get();
        if (previous != view) {
            mc.options.renderDistance().set(view);
            mc.options.broadcastOptions();
        }
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] VIEW_SET requested={} previous={} effective={}",
                view,
                previous,
                mc.options.getEffectiveRenderDistance());
    }

    private static boolean dispatchInitialTeleport(Minecraft mc) {
        String targetValue = System.getProperty("maxy.autotest.teleport", "");
        if (targetValue.isBlank()) {
            return true;
        }

        Vec3 target = parsePos(targetValue);
        if (target == null) {
            MaxYMod.LOGGER.warn("[MaxYMovementBenchmark] invalid teleport target '{}'", targetValue);
            return true;
        }

        initialTarget = target;
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return false;
        }

        UUID playerId = mc.player.getUUID();
        if (server.getPlayerList().getPlayer(playerId) == null) {
            return false;
        }

        ResourceKey<Level> dimension = teleportDimension(mc);
        server.execute(() -> {
            ServerLevel level = server.getLevel(dimension);
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (level == null || player == null) {
                MaxYMod.LOGGER.info(
                        "[MaxYMovementBenchmark] TELEPORT available=false dimension={} target={}",
                        dimension.location(),
                        vec(target));
                return;
            }

            player.teleportTo(level, target.x, target.y, target.z, player.getYRot(), player.getXRot());
            player.setDeltaMovement(Vec3.ZERO);
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] TELEPORT dimension={} target={} playerPos={}",
                    dimension.location(),
                    vec(target),
                    vec(player.position()));
        });
        return true;
    }

    private static void schedulePreparePlayer(Minecraft mc, Vec3 pos) {
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            prepareFailed = true;
            return;
        }

        UUID playerId = mc.player.getUUID();
        ResourceKey<Level> dimension = teleportDimension(mc);
        String label = currentScenario.label();
        server.execute(() -> {
            ServerLevel level = server.getLevel(dimension);
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (level == null || player == null) {
                prepareFailed = true;
                MaxYMod.LOGGER.info(
                        "[MaxYMovementBenchmark] PLAYER_PREPARE failed label={} dimension={} level={} player={}",
                        label,
                        dimension.location(),
                        level != null,
                        player != null);
                return;
            }

            player.setInvulnerable(true);
            player.setNoGravity(true);
            player.teleportTo(level, pos.x, pos.y, pos.z, player.getYRot(), player.getXRot());
            player.setDeltaMovement(Vec3.ZERO);
            SectionBenchmarkRecorder.setTargetLevel(level);
            SectionRuntime runtime = SectionRuntime.get(level);
            SectionRuntime.SectionStats stats = runtime == null ? null : runtime.snapshot();
            settleArmed = true;
            settleTimedOut = false;
            settleFlushDone = false;
            settleElapsed = 0;
            settleStableTicks = 0;
            settleLastColumns = -1;
            settleLastHolders = -1;
            settleLastTickets = -1;
            settleLabel = label;
            settleLevel = level;
            settleFinished = false;
            serverPrepared = true;
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] PLAYER_PREPARE label={} dimension={} pos={} "
                            + "requestedViewDistance={} serverViewDistance={} columns={} holders={} tickets={} "
                            + "activeSections={} storeSections={}",
                    label,
                    dimension.location(),
                    vec(player.position()),
                    player.requestedViewDistance(),
                    server.getPlayerList().getViewDistance(),
                    stats == null ? -1 : stats.columns(),
                    stats == null ? -1 : stats.holders(),
                    stats == null ? -1 : stats.tickets(),
                    stats == null ? -1 : stats.activeSections(),
                    stats == null ? -1 : stats.storeSections());
        });
    }

    private static PlanSpec createPlanSpec(Minecraft mc, Scenario scenario) {
        if (scenario.path() == Path.STATIC) {
            return new PlanSpec(scenario.label(), true, scenarioStart, Vec3.ZERO, STATIC_TICKS);
        }

        if (scenario.path() == Path.VERTICAL) {
            double startY = scenarioStart.y;
            double endY = Math.min(mc.level.getMaxBuildHeight() - 8.0D, startY + VERTICAL_RANGE_BLOCKS);
            double distance = endY - startY;
            if (distance < STEP_BLOCKS) {
                return null;
            }
            int ticks = (int) Math.ceil(distance / STEP_BLOCKS) + 1;
            Vec3 step = new Vec3(0.0D, distance / Math.max(1, ticks - 1), 0.0D);
            return new PlanSpec(scenario.label(), false, scenarioStart, step, ticks);
        }

        double endX = scenarioStart.x - HORIZONTAL_RANGE_BLOCKS;
        double distance = scenarioStart.x - endX;
        if (distance < STEP_BLOCKS) {
            return null;
        }
        int ticks = (int) Math.ceil(distance / STEP_BLOCKS) + 1;
        Vec3 step = new Vec3(-distance / Math.max(1, ticks - 1), 0.0D, 0.0D);
        return new PlanSpec(scenario.label(), false, scenarioStart, step, ticks);
    }

    private static void armPlan(
            MinecraftServer server,
            ResourceKey<Level> dimension,
            UUID playerId,
            PlanSpec spec) {
        ServerLevel level = server.getLevel(dimension);
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (level == null || player == null) {
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] PLAN_ARM failed label={} dimension={} level={} player={}",
                    spec.label(),
                    dimension.location(),
                    level != null,
                    player != null);
            planFinished = true;
            return;
        }

        planLevel = level;
        planPlayer = player;
        planSpec = spec;
        planElapsed = 0;
        planRunning = false;
        planStopPending = false;
        planArmed = true;
        planFinished = false;
        SectionBenchmarkRecorder.setTargetLevel(level);
        SectionRuntime runtime = SectionRuntime.get(level);
        SectionRuntime.SectionStats stats = runtime == null ? null : runtime.snapshot();
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] PLAN_ARM label={} static={} start={} step={} ticks={} settleTimedOut={} "
                        + "requestedViewDistance={} serverViewDistance={} columns={} holders={} tickets={} "
                        + "activeSections={}",
                spec.label(),
                spec.staticPlan(),
                vec(new Vec3(spec.start().x, spec.start().y, spec.start().z)),
                vec(spec.step()),
                spec.ticks(),
                settleTimedOut,
                player.requestedViewDistance(),
                server.getPlayerList().getViewDistance(),
                stats == null ? -1 : stats.columns(),
                stats == null ? -1 : stats.holders(),
                stats == null ? -1 : stats.tickets(),
                stats == null ? -1 : stats.activeSections());
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onServerTickPre(ServerTickEvent.Pre event) {
        if (!ENABLED || !planArmed) {
            return;
        }

        if (!planRunning) {
            planRunning = true;
            planElapsed = 0;
            SectionBenchmarkRecorder.startWindow(planSpec.label());
        }

        PlanSpec spec = planSpec;
        if (spec == null) {
            planArmed = false;
            planRunning = false;
            planStopPending = true;
            return;
        }

        if (!spec.staticPlan()) {
            Vec3 position = new Vec3(
                    spec.start().x + spec.step().x * planElapsed,
                    spec.start().y + spec.step().y * planElapsed,
                    spec.start().z + spec.step().z * planElapsed);
            if (planLevel != null && planPlayer != null) {
                planPlayer.teleportTo(
                        planLevel,
                        position.x,
                        position.y,
                        position.z,
                        planPlayer.getYRot(),
                        planPlayer.getXRot());
                planPlayer.setDeltaMovement(Vec3.ZERO);
            }
        }

        planElapsed++;
        if (planElapsed >= spec.ticks()) {
            planArmed = false;
            planRunning = false;
            planStopPending = true;
        }
    }

    private static void tickSettle() {
        if (!settleArmed) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(settleLevel);
        if (runtime == null) {
            settleArmed = false;
            settleFinished = true;
            return;
        }

        SectionRuntime.SectionStats stats = runtime.snapshot();
        settleElapsed++;
        boolean stable = stats.pendingUnloads() == 0
                && stats.columns() == settleLastColumns
                && stats.holders() == settleLastHolders
                && stats.tickets() == settleLastTickets;
        if (stable) {
            settleStableTicks++;
        } else {
            settleStableTicks = 0;
        }
        settleLastColumns = stats.columns();
        settleLastHolders = stats.holders();
        settleLastTickets = stats.tickets();

        if (settleElapsed >= SETTLE_MIN_TICKS && settleStableTicks >= SETTLE_STABLE_TICKS) {
            if (!settleFlushDone) {
                settleFlushDone = true;
                settleStableTicks = 0;
                MaxYMod.LOGGER.info(
                        "[MaxYMovementBenchmark] SETTLE_FLUSH label={} elapsedTicks={} "
                                + "columns={} holders={} tickets={} activeSections={} pendingUnloads={}",
                        settleLabel,
                        settleElapsed,
                        stats.columns(),
                        stats.holders(),
                        stats.tickets(),
                        stats.activeSections(),
                        stats.pendingUnloads());
                try {
                    settleLevel.save(null, true, false);
                } catch (RuntimeException exception) {
                    MaxYMod.LOGGER.warn(
                            "[MaxYMovementBenchmark] SETTLE_FLUSH failed label={}",
                            settleLabel,
                            exception);
                }
                return;
            }

            settleArmed = false;
            settleFinished = true;
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] SETTLE_DONE label={} elapsedTicks={} stableTicks={} "
                            + "columns={} holders={} tickets={} activeSections={} pendingUnloads={}",
                    settleLabel,
                    settleElapsed,
                    settleStableTicks,
                    stats.columns(),
                    stats.holders(),
                    stats.tickets(),
                    stats.activeSections(),
                    stats.pendingUnloads());
            return;
        }

        if (settleElapsed >= SETTLE_MAX_TICKS) {
            settleArmed = false;
            settleFinished = true;
            settleTimedOut = true;
            MaxYMod.LOGGER.warn(
                    "[MaxYMovementBenchmark] SETTLE_TIMEOUT label={} elapsedTicks={} stableTicks={} "
                            + "columns={} holders={} tickets={} activeSections={} pendingUnloads={}",
                    settleLabel,
                    settleElapsed,
                    settleStableTicks,
                    stats.columns(),
                    stats.holders(),
                    stats.tickets(),
                    stats.activeSections(),
                    stats.pendingUnloads());
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTickPost(ServerTickEvent.Post event) {
        if (!ENABLED) {
            return;
        }

        tickSettle();
        if (drainArmed) {
            tickDrain();
            return;
        }

        if (!planStopPending) {
            return;
        }

        planStopPending = false;
        SectionBenchmarkRecorder.stopAndReport();
        String label = planSpec == null ? "unknown" : planSpec.label();
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] PLAN_DONE label={} playerPos={}",
                label,
                planPlayer == null ? "unavailable" : vec(planPlayer.position()));
        if (planSpec != null && !planSpec.staticPlan() && DRAIN_TICKS > 0) {
            drainArmed = true;
            drainTicks = 0;
            drainLabel = label + "/drain";
            SectionBenchmarkRecorder.startWindow(drainLabel);
            MaxYMod.LOGGER.info(
                    "[MaxYMovementBenchmark] PLAN_DRAIN_START label={} ticks={}",
                    drainLabel,
                    DRAIN_TICKS);
        } else {
            planFinished = true;
        }
    }

    private static void tickDrain() {
        drainTicks++;
        if (drainTicks < DRAIN_TICKS) {
            return;
        }

        drainArmed = false;
        SectionBenchmarkRecorder.stopAndReport();
        MaxYMod.LOGGER.info(
                "[MaxYMovementBenchmark] PLAN_DRAIN_DONE label={} playerPos={}",
                drainLabel,
                planPlayer == null ? "unavailable" : vec(planPlayer.position()));
        planFinished = true;
    }

    private static ResourceKey<Level> teleportDimension(Minecraft mc) {
        String value = System.getProperty("maxy.autotest.teleportDimension", "");
        if (value.isBlank()) {
            return mc.level.dimension();
        }

        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(value.trim()));
    }

    private static Vec3 parsePos(String value) {
        String[] parts = value.split(",");
        if (parts.length != 3) {
            return null;
        }

        try {
            return new Vec3(
                    Double.parseDouble(parts[0].trim()),
                    Double.parseDouble(parts[1].trim()),
                    Double.parseDouble(parts[2].trim()));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static String vec(Vec3 pos) {
        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f", pos.x, pos.y, pos.z);
    }

    private enum Stage {
        WAIT_WORLD,
        SETUP,
        VIEW_SETTLE,
        RUNNING,
        SCENARIO_GAP,
        RESTORE,
        DONE
    }

    private enum Path {
        STATIC,
        VERTICAL,
        HORIZONTAL
    }

    private record Scenario(String label, int view, Path path) {
    }

    private record PlanSpec(String label, boolean staticPlan, Vec3 start, Vec3 step, int ticks) {
    }
}
