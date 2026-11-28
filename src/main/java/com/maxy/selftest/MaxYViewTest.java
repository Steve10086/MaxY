package com.maxy.selftest;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import com.mojang.authlib.GameProfile;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Server-side check of the view rings with real player objects: fake players are placed in the level
 * with the given view distance, and the server's own per-tick view update drives them. Players spaced
 * closer than their rings overlap, so their holders are shared.
 *
 * <p>Phases: every player settles and is checked; the first player leaves and the others are checked
 * again (their holders must survive and the shared records must stay consistent); the rest leave and
 * the shared-holder bookkeeping must be empty. Output lines start with {@code VIEWTEST}.</p>
 *
 * <p>{@code /maxy viewtest <x> <z> <viewDistance> [players spacingBlocks]}</p>
 * <p>{@code /maxy viewrings <x> <z> <inner> <outer> <far>}: one player whose client sends its rings.</p>
 */
public final class MaxYViewTest {
    /** Ticks after which an unfinished run fails. */
    private static final long MAX_TICKS = 20_000L;
    /** Ticks without any change before a phase is judged. */
    private static final long STABLE_TICKS = 400L;
    private static final long REPORT_TICKS = 300L;
    /** Ticks between probes of the view (the probe is O(view size)). */
    private static final long PROBE_TICKS = 10L;
    private static long lastProbeTick = Long.MIN_VALUE;

    private enum Phase {
        SETTLE, AFTER_FIRST_LEFT, AFTER_ALL_LEFT, DONE
    }

    private static boolean running;
    private static MinecraftServer server;
    private static ServerLevel level;
    private static SectionRuntime runtime;
    private static final List<ServerPlayer> PLAYERS = new ArrayList<>();
    /** The view ids of this run's players (the test's own holders are checked by these, not by the whole level). */
    private static final List<UUID> RUN_VIEW_IDS = new ArrayList<>();
    private static CommandSourceStack feedback;
    private static Phase phase = Phase.DONE;
    private static long startTick;
    /** The requested view distance of the run (the rings are cut to the server's view distance). */
    private static int requestedViewDistance;
    /** The rings the client sent for the run (0 = none sent: the defaults, see checkPlayers). */
    private static int ringInner;
    private static int ringOuter;
    private static int ringFar;
    private static long lastChangeTick;
    /** Wall clock of the run's start and of its last input change (the view's settle time), and the installs before it. */
    private static long startNanos;
    private static long lastChangeNanos;
    private static long installsAtStart;
    private static long lastReportTick;
    private static String lastSignature = "";
    private static final List<String> FAILURES = new ArrayList<>();

    private MaxYViewTest() {
    }

    public static int start(CommandSourceStack source, int blockX, int blockZ, int viewDistance,
            int players, int spacingBlocks) {
        if (running) {
            source.sendFailure(Component.literal("VIEWTEST already running"));
            return 0;
        }
        ServerLevel serverLevel = source.getLevel();
        SectionRuntime sectionRuntime = SectionRuntime.get(serverLevel);
        if (sectionRuntime == null) {
            source.sendFailure(Component.literal("VIEWTEST this level has no section runtime"));
            return 0;
        }
        server = source.getServer();
        level = serverLevel;
        runtime = sectionRuntime;
        PLAYERS.clear();
        RUN_VIEW_IDS.clear();
        FAILURES.clear();
        for (int index = 0; index < players; index++) {
            int x = blockX + index * spacingBlocks;
            // Non-blocking: a synchronous getChunk here waited for the start column's whole generation
            // neighbourhood in one tick (a 13-18 s "Can't keep up" at every fresh view start).
            int y = serverLevel.getChunkSource().getChunkNow(x >> 4, blockZ >> 4) == null
                    ? 200
                    : serverLevel.getHeight(Heightmap.Types.WORLD_SURFACE, x, blockZ) + 1;
            GameProfile profile = new GameProfile(
                    UUID.nameUUIDFromBytes(("maxy-viewtest-" + index).getBytes(StandardCharsets.UTF_8)),
                    "MaxYView" + index);
            FakePlayer fake = FakePlayerFactory.get(serverLevel, profile);
            // FakePlayer overrides updateOptions with a no-op: set the field the server reads.
            setRequestedViewDistance(fake, viewDistance);
            fake.setPos(x + 0.5D, y, blockZ + 0.5D);
            serverLevel.addNewPlayer(fake);
            PLAYERS.add(fake);
            RUN_VIEW_IDS.add(profile.getId());
        }
        requestedViewDistance = viewDistance;
        feedback = source;
        phase = Phase.SETTLE;
        startTick = server.getTickCount();
        startNanos = System.nanoTime();
        lastChangeNanos = startNanos;
        installsAtStart = runtime.installCount();
        com.maxy.section.generation.GenerationTimings.reset();
        lastChangeTick = startTick;
        lastReportTick = startTick;
        lastProbeTick = Long.MIN_VALUE;
        lastSignature = "";
        ringInner = 0;
        ringOuter = 0;
        ringFar = 0;
        running = true;
        say("start players=" + players + " spacing=" + spacingBlocks + " viewDistance=" + viewDistance
                + " at " + blockX + "," + blockZ);
        return 1;
    }

    /**
     * One player whose client sends its three rings, as ViewRingsPayload does: /maxy viewrings. Its requested
     * view distance is the largest ring, as the client's view distance is the max of its rings.
     */
    public static int startWithRings(CommandSourceStack source, int blockX, int blockZ,
            int inner, int outer, int far) {
        if (start(source, blockX, blockZ, far, 1, 0) == 0) {
            return 0;
        }
        ringInner = inner;
        ringOuter = outer;
        ringFar = far;
        runtime.setClientViewRings(PLAYERS.get(0).getUUID(), inner, outer, far);
        return 1;
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (walking && event.getServer() == server) {
            walkStep();
        }
        if (!running || event.getServer() != server) {
            return;
        }
        try {
            step();
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.error("MaxY viewtest failed", exception);
            fail("exception " + exception);
            finish();
        }
    }

    private static void step() {
        long now = server.getTickCount();
        if (now - startTick > MAX_TICKS) {
            fail("timeout in phase " + phase);
            finish();
            return;
        }
        // The probe walks every holder of every player: once per tick it would load the server by itself.
        if (lastProbeTick != Long.MIN_VALUE && now - lastProbeTick < PROBE_TICKS) {
            return;
        }
        lastProbeTick = now;
        List<SectionRuntime.ViewReport> reports = new ArrayList<>();
        boolean pending = false;
        StringBuilder signature = new StringBuilder();
        for (ServerPlayer player : PLAYERS) {
            SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
            if (report == null) {
                fail("a player has no view report");
                finish();
                return;
            }
            reports.add(report);
            pending |= report.pendingFarColumns() > 0;
            signature.append(report.innerLoaded()).append('/').append(report.outerHolders()).append('/')
                    .append(report.outerLoaded()).append('/').append(report.farHolders()).append('/')
                    .append(report.farLoaded()).append(';');
        }
        SectionRuntime.SharingReport sharing = runtime.sharingReport();
        signature.append(sharing.holderPositions()).append('/').append(sharing.sharedPositions());
        if (!signature.toString().equals(lastSignature)) {
            lastSignature = signature.toString();
            lastChangeTick = now;
            lastChangeNanos = System.nanoTime();
        }
        if (now - lastReportTick >= REPORT_TICKS) {
            lastReportTick = now;
            say("t=" + (now - startTick) + " phase=" + phase + " " + describe(reports) + " " + describe(sharing));
        }
        boolean stable = now - lastChangeTick >= STABLE_TICKS && !pending;
        if (!stable) {
            return;
        }
        switch (phase) {
            case SETTLE -> {
                reportTiming();
                say("settled " + describe(reports) + " " + describe(sharing));
                checkPlayers("settled", PLAYERS);
                if (PLAYERS.size() > 1) {
                    removePlayer(PLAYERS.remove(0));
                    say("player 0 left");
                    phase = Phase.AFTER_FIRST_LEFT;
                } else {
                    removeAll();
                    phase = Phase.AFTER_ALL_LEFT;
                }
                lastChangeTick = now;
            }
            case AFTER_FIRST_LEFT -> {
                say("after first left " + describe(reports) + " " + describe(sharing));
                checkPlayers("after first left", PLAYERS);
                removeAll();
                phase = Phase.AFTER_ALL_LEFT;
                lastChangeTick = now;
            }
            case AFTER_ALL_LEFT -> {
                say("after all left " + describe(sharing));
                // A real player in the level holds sections too: only the holders of this run's players must be gone.
                int leftover = 0;
                for (UUID viewId : RUN_VIEW_IDS) {
                    leftover += runtime.heldPositionCount(viewId);
                }
                if (leftover != 0 || sharing.membershipMismatches() != 0) {
                    fail("holders of this run are not gone after every player left: holders="
                            + leftover + " mismatches=" + sharing.membershipMismatches());
                }
                finish();
            }
            case DONE -> {
            }
        }
    }

    /** Players still in the level: inner complete, outer and far holders loaded, shared records consistent. */
    private static void checkPlayers(String label, List<ServerPlayer> players) {
        for (ServerPlayer player : players) {
            SectionRuntime.ViewReport report = runtime.viewReport(player.getUUID());
            if (report == null) {
                fail(label + ": a player lost its view");
                continue;
            }
            if (report.innerTotal() == 0 || report.innerLoaded() != report.innerTotal()) {
                fail(label + ": inner ring incomplete " + report.innerLoaded() + "/" + report.innerTotal());
            }
            // Rings are cut to the player's view radius (vanilla's view distance: the requested one, capped by
            // the server's): a ring that the cut leaves empty has no holders.
            int cap = Math.min(Math.max(2, requestedViewDistance), Math.max(2, server.getPlayerList().getViewDistance()));
            int inner = Math.min(Math.max(2, ringInner > 0 ? ringInner : requestedViewDistance), cap);
            int outer = Math.min(Math.max(inner, ringOuter > 0 ? ringOuter : 10), cap);
            int far = Math.min(Math.max(outer, ringFar > 0 ? ringFar : 15), cap);
            if (outer > inner) {
                if (report.outerHolders() == 0 || report.outerLoaded() != report.outerHolders()) {
                    fail(label + ": outer holders not loaded " + report.outerLoaded() + "/" + report.outerHolders());
                }
            } else if (report.outerHolders() != 0) {
                fail(label + ": a cut outer ring still has holders: " + report.outerHolders());
            }
            if (far > outer) {
                if (report.farHolders() == 0 || report.farLoaded() != report.farHolders()) {
                    fail(label + ": far holders not loaded " + report.farLoaded() + "/" + report.farHolders());
                }
            } else if (report.farHolders() != 0) {
                fail(label + ": a cut far ring still has holders: " + report.farHolders());
            }
        }
        SectionRuntime.SharingReport sharing = runtime.sharingReport();
        if (sharing.membershipMismatches() != 0) {
            fail(label + ": " + sharing.membershipMismatches() + " holder records disagree with the views");
        }
    }

    private static void removeAll() {
        for (ServerPlayer player : List.copyOf(PLAYERS)) {
            PLAYERS.remove(player);
            removePlayer(player);
        }
    }

    private static void removePlayer(ServerPlayer player) {
        ServerLevel playerLevel = player.serverLevel();
        SectionRuntime playerRuntime = SectionRuntime.get(playerLevel);
        if (playerRuntime != null) {
            playerRuntime.removeView(player.getUUID());
        }
        playerLevel.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
    }

    /** Fake players kept in the level for measurements (/maxy fakeview hold): not part of a run. */
    private static final List<ServerPlayer> HELD = new ArrayList<>();

    public static int hold(CommandSourceStack source, int blockX, int blockZ, int viewDistance) {
        ServerLevel serverLevel = source.getLevel();
        if (SectionRuntime.get(serverLevel) == null) {
            source.sendFailure(Component.literal("VIEWTEST this level has no section runtime"));
            return 0;
        }
        serverLevel.getChunk(blockX >> 4, blockZ >> 4);
        int y = serverLevel.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ) + 1;
        int index = HELD.size();
        GameProfile profile = new GameProfile(
                UUID.nameUUIDFromBytes(("maxy-held-" + index).getBytes(StandardCharsets.UTF_8)),
                "MaxYHeld" + index);
        FakePlayer fake = FakePlayerFactory.get(serverLevel, profile);
        setRequestedViewDistance(fake, viewDistance);
        fake.setPos(blockX + 0.5D, y, blockZ + 0.5D);
        serverLevel.addNewPlayer(fake);
        HELD.add(fake);
        say("held player " + index + " at " + blockX + " " + y + " " + blockZ + " viewDistance=" + viewDistance);
        return 1;
    }

    public static int releaseHeld(CommandSourceStack source) {
        int count = HELD.size();
        for (ServerPlayer player : List.copyOf(HELD)) {
            HELD.remove(player);
            removePlayer(player);
        }
        say("released " + count + " held players");
        return count;
    }

    /**
     * How fast the view generated: the wall clock from the start to the last input change (the view settled there),
     * the sections it installed in that time, and the generation stages' timings, all for this run only.
     */
    private static void reportTiming() {
        long installs = runtime.installCount() - installsAtStart;
        double settleSeconds = (lastChangeNanos - startNanos) / 1e9;
        double perSecond = installs / Math.max(settleSeconds, 1e-3);
        String summary = String.format(
                "timing: settled %.2f s after start, %d sections installed (%.1f per s), viewDistance=%d players=%d",
                settleSeconds, installs, perSecond, requestedViewDistance, PLAYERS.size());
        MaxYMod.LOGGER.info("VIEWTEST {}", summary);
        for (String line : com.maxy.section.generation.GenerationTimings.report(level.getSectionsCount())) {
            MaxYMod.LOGGER.info("VIEWTEST {}", line);
        }
        say(summary);
    }

    private static void finish() {
        String result = FAILURES.isEmpty() ? "PASS"
                : "FAIL " + FAILURES.get(0) + (FAILURES.size() > 1 ? " (+" + (FAILURES.size() - 1) + " more)" : "");
        say("result=" + result);
        for (String failure : FAILURES) {
            say("failure: " + failure);
        }
        // A timeout or exception must not leave players in the level.
        removeAll();
        phase = Phase.DONE;
        running = false;
    }

    private static void fail(String reason) {
        FAILURES.add(reason);
        say("FAIL " + reason);
    }

    private static String describe(List<SectionRuntime.ViewReport> reports) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < reports.size(); index++) {
            SectionRuntime.ViewReport report = reports.get(index);
            text.append("p").append(index).append("[inner=").append(report.innerLoaded()).append('/')
                    .append(report.innerTotal()).append(" outer=").append(report.outerLoaded()).append('/')
                    .append(report.outerHolders()).append(" far=").append(report.farLoaded()).append('/')
                    .append(report.farHolders()).append("] ");
        }
        return text.toString().trim();
    }

    private static String describe(SectionRuntime.SharingReport sharing) {
        return "shared[holders=" + sharing.holderPositions() + " shared=" + sharing.sharedPositions()
                + " mismatches=" + sharing.membershipMismatches() + "]";
    }

    private static void setRequestedViewDistance(ServerPlayer target, int viewDistance) {
        try {
            Field field = ServerPlayer.class.getDeclaredField("requestedViewDistance");
            field.setAccessible(true);
            field.setInt(target, viewDistance);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("cannot set the requested view distance", exception);
        }
    }

    private static void say(String text) {
        String line = "VIEWTEST " + text;
        MaxYMod.LOGGER.info(line);
        if (feedback != null) {
            feedback.sendSuccess(() -> Component.literal(line), false);
        }
    }

    // ---- viewwalk: a fake player flying at a constant speed, the front of the generation (SectionRuntime.frontStats).

    private static boolean walking;
    private static ServerPlayer walkPlayer;
    private static double walkX;
    private static double walkStartX;
    private static double walkBlocksPerTick;
    private static long walkStartTick;
    private static long walkEndTick;
    private static long idleEndTick;
    private static long releaseEndTick;
    private static boolean walkerLeft;
    private static boolean walkerIdleLogged;
    private static long walkFinishedAtLast;
    /** TEMP: visibility searches counted at the last VIEWWALK line (searches per 20 ticks). */
    private static long walkSearchesAtLast;
    private static long walkSaveNanosAtLast;
    private static long walkSaveCountAtLast;
    private static long walkSearchNanosAtLast;
    private static long walkTickServerAtLast;
    private static long walkWaitAtLast;
    private static long walkMaxyTickAtLast;
    private static long walkLevelTickAtLast;
    private static long walkChunkTickAtLast;
    private static long walkTickChunksAtLast;
    private static long walkDistanceAtLast;
    private static long walkChunkMapAtLast;
    private static long walkUnloadNanosAtLast;
    private static long walkUnloadCountAtLast;
    private static long walkProcessUnloadsAtLast;
    private static long walkSaveIfNeededAtLast;
    private static long walkLevelUnloadAtLast;
    private static long walkRunnableNanosAtLast;
    private static long walkRunnableCountAtLast;
    private static long walkScheduleCallsAtLast;
    private static long walkNotReadyAtLast;

    /**
     * A fake player at (x, z) flying in +x at {@code blocksPerSecond} for {@code seconds}. Every second the log
     * gets the front: sections generated inside the views per second, sections in flight (inside a view and in all),
     * sections waiting for their turn, and the inner box's sections not loaded. {@code VIEWWALK done} at the end.
     */
    public static int walk(CommandSourceStack source, int blockX, int blockZ, int viewDistance,
            int blocksPerSecond, int seconds, boolean vanilla) {
        if (running || walking) {
            source.sendFailure(Component.literal("VIEWTEST a run is already going"));
            return 0;
        }
        ServerLevel serverLevel = source.getLevel();
        SectionRuntime sectionRuntime = SectionRuntime.get(serverLevel);
        if (sectionRuntime == null && !vanilla) {
            source.sendFailure(Component.literal("VIEWTEST this level has no section runtime"));
            return 0;
        }
        server = source.getServer();
        level = serverLevel;
        runtime = sectionRuntime;
        int y = serverLevel.getChunkSource().getChunkNow(blockX >> 4, blockZ >> 4) == null
                ? 200
                : serverLevel.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ) + 1;
        GameProfile profile = new GameProfile(
                UUID.nameUUIDFromBytes("maxy-viewwalk".getBytes(StandardCharsets.UTF_8)), "MaxYWalk");
        FakePlayer fake = FakePlayerFactory.get(serverLevel, profile);
        setRequestedViewDistance(fake, viewDistance);
        fake.setPos(blockX + 0.5D, y, blockZ + 0.5D);
        serverLevel.addNewPlayer(fake);
        walkPlayer = fake;
        requestedViewDistance = viewDistance;
        // TEMP: explicit ring radii for the walker ("inner,outer,far"), e.g. MAXY_WALK_RINGS=6,8,14. Without it the
        // rings are the defaults (inner = view distance). The far ring is capped by the requested view distance.
        // TEMP: the server view distance sets vanilla's player tickets (PlayerTicketTracker.viewDistance); set it
        // explicitly to test whether those tickets follow it (MAXY_WALK_SERVER_VIEW=14).
        String serverView = System.getenv("MAXY_WALK_SERVER_VIEW");
        if (serverView != null) {
            server.getPlayerList().setViewDistance(Integer.parseInt(serverView.trim()));
            say("server view distance set to " + serverView.trim());
        }
        String rings = System.getenv("MAXY_WALK_RINGS");
        if (rings != null && runtime != null) {
            String[] parts = rings.split(",");
            runtime.setClientViewRings(fake.getUUID(), Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim()));
            say("walk rings inner=" + parts[0].trim() + " outer=" + parts[1].trim() + " far=" + parts[2].trim());
        }
        walkX = blockX + 0.5D;
        walkStartX = walkX;
        walkBlocksPerTick = blocksPerSecond / 20.0D;
        walkStartTick = server.getTickCount();
        walkEndTick = walkStartTick + 20L * seconds;
        // Two phases after the walk: idle (the walker stands still and stays in the level, so the rings hold), then
        // release (the walker leaves, so the tickets go and the chunks can unload). The memory question is the idle one.
        int idleSeconds = Integer.parseInt(System.getenv().getOrDefault("MAXY_WALK_IDLE_SECONDS", "120"));
        int releaseSeconds = Integer.parseInt(System.getenv().getOrDefault("MAXY_WALK_RELEASE_SECONDS", "120"));
        idleEndTick = walkEndTick + 20L * idleSeconds;
        releaseEndTick = idleEndTick + 20L * releaseSeconds;
        walkerLeft = false;
        walkerIdleLogged = false;
        walkFinishedAtLast = runtime == null ? 0 : runtime.finishedInViewCount();
        walkSearchesAtLast = runtime == null ? 0 : runtime.visibilitySearchCount();
        walkSaveNanosAtLast = com.maxy.section.MaxYMeasure.SAVE_NANOS.get();
        walkSaveCountAtLast = com.maxy.section.MaxYMeasure.SAVE_COUNT.get();
        walkSearchNanosAtLast = com.maxy.section.MaxYMeasure.SEARCH_NANOS.get();
        walkTickServerAtLast = com.maxy.section.MaxYMeasure.TICK_SERVER_NANOS.get();
        walkWaitAtLast = com.maxy.section.MaxYMeasure.WAIT_NANOS.get();
        walkMaxyTickAtLast = com.maxy.section.MaxYMeasure.MAXY_TICK_NANOS.get();
        walkLevelTickAtLast = com.maxy.section.MaxYMeasure.LEVEL_TICK_NANOS.get();
        walkChunkTickAtLast = com.maxy.section.MaxYMeasure.CHUNK_TICK_NANOS.get();
        walkTickChunksAtLast = com.maxy.section.MaxYMeasure.TICK_CHUNKS_NANOS.get();
        walkDistanceAtLast = com.maxy.section.MaxYMeasure.DISTANCE_UPDATE_NANOS.get();
        walkChunkMapAtLast = com.maxy.section.MaxYMeasure.CHUNK_MAP_TICK_NANOS.get();
        walkUnloadNanosAtLast = com.maxy.section.MaxYMeasure.UNLOAD_NANOS.get();
        walkUnloadCountAtLast = com.maxy.section.MaxYMeasure.UNLOAD_COUNT.get();
        walkProcessUnloadsAtLast = com.maxy.section.MaxYMeasure.PROCESS_UNLOADS_NANOS.get();
        walkSaveIfNeededAtLast = com.maxy.section.MaxYMeasure.SAVE_IF_NEEDED_NANOS.get();
        walkLevelUnloadAtLast = com.maxy.section.MaxYMeasure.LEVEL_UNLOAD_NANOS.get();
        walkRunnableNanosAtLast = com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_NANOS.get();
        walkRunnableCountAtLast = com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_COUNT.get();
        walkScheduleCallsAtLast = com.maxy.section.MaxYMeasure.SCHEDULE_UNLOAD_CALLS.get();
        walkNotReadyAtLast = com.maxy.section.MaxYMeasure.NOT_READY_CALLS.get();
        com.maxy.section.MaxYMeasure.reset(); // TEMP measurement
        com.maxy.section.generation.GenerationTimings.reset();
        feedback = source;
        setWalkPipeline(vanilla);
        walking = true;
        say("walk start at " + blockX + "," + blockZ + " viewDistance=" + viewDistance + " speed=" + blocksPerSecond
                + " blocks/s for " + seconds + " s");
        return 1;
    }

    private static void walkStep() {
        long now = server.getTickCount();
        if (now < walkEndTick) {
            walkX += walkBlocksPerTick;
            walkPlayer.setPos(walkX, walkPlayer.getY(), walkPlayer.getZ());
            // FakePlayer.tick is empty, so vanilla's chunk tracking (ServerPlayer.tick -> ServerChunkCache.move) never
            // follows it: the chunk tickets stayed at the start and the chunks ahead never loaded. A real player's tick does this.
            walkPlayer.serverLevel().getChunkSource().move(walkPlayer);
        }
        long elapsed = now - walkStartTick;
        if (elapsed > 0 && elapsed % 20 == 0) {
            long finished = runtime == null ? 0 : runtime.finishedInViewCount();
            SectionRuntime.FrontStats front = runtime == null
                    ? new SectionRuntime.FrontStats(0, 0, 0, 0) : runtime.frontStats();
            long searches = runtime == null ? 0 : runtime.visibilitySearchCount();
            MaxYMod.LOGGER.info("VIEWWALK t={}s x+{} finishedInView/s={} inFlightView={} inFlightTotal={} waiting={} missingInner={} visSearches/20ticks={}",
                    elapsed / 20, Math.round(walkX - walkStartX), finished - walkFinishedAtLast,
                    front.inFlightView(), front.inFlightTotal(), front.waitingView(), front.missingInner(),
                    searches - walkSearchesAtLast);
            walkFinishedAtLast = finished;
            walkSearchesAtLast = searches;
            MaxYMod.LOGGER.info("VIEWWALK hops: {}", com.maxy.section.MaxYMeasure.hopWindowReport()); // TEMP measurement
            MaxYMod.LOGGER.info("VIEWWALK ticketClass cumulative: {}", com.maxy.section.MaxYMeasure.ticketClassReport()); // TEMP measurement
            // TEMP measurement: which ticket types hold positions, and the holders by level (FULL or not).
            {
                net.minecraft.server.level.DistanceManager census = ((com.maxy.mixin.ChunkMapDistanceManagerAccessor)
                        walkPlayer.serverLevel().getChunkSource()).maxy$distanceManager();
                java.util.Map<String, Integer> byType = new java.util.TreeMap<>();
                for (net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>> set
                        : ((com.maxy.mixin.DistanceManagerTicketsAccessor) census).maxy$tickets().values()) {
                    for (net.minecraft.server.level.Ticket<?> ticket : set) {
                        byType.merge(ticket.getType().toString() + "@" + ticket.getTicketLevel(), 1, Integer::sum);
                    }
                }
                int full = 0;
                int border = 0;
                // FULL holders by where they are: near the walker (<= 10), near another player (<= 34), elsewhere.
                int[] fullWhere = new int[3];
                net.minecraft.world.level.ChunkPos walkerChunk = walkPlayer.chunkPosition();
                java.util.List<net.minecraft.world.level.ChunkPos> others = new java.util.ArrayList<>();
                for (net.minecraft.server.level.ServerPlayer other : walkPlayer.serverLevel().players()) {
                    if (other != walkPlayer) {
                        others.add(other.chunkPosition());
                    }
                }
                for (net.minecraft.server.level.ChunkHolder censusHolder : ((com.maxy.mixin.ChunkMapStopAccessor) (Object)
                        walkPlayer.serverLevel().getChunkSource().chunkMap).maxy$updatingChunkMap().values()) {
                    if (censusHolder.getTicketLevel() <= 33) {
                        full++;
                        net.minecraft.world.level.ChunkPos at = censusHolder.getPos();
                        if (at.getChessboardDistance(walkerChunk) <= 10) {
                            fullWhere[0]++;
                        } else if (others.stream().anyMatch(o -> at.getChessboardDistance(o) <= 34)) {
                            fullWhere[1]++;
                        } else {
                            fullWhere[2]++;
                        }
                    } else {
                        border++;
                    }
                }
                MaxYMod.LOGGER.info("VIEWWALK census: holders full={} (nearWalker={} nearOther={} elsewhere={}) border={} | otherPlayers={} | tickets {}",
                        full, fullWhere[0], fullWhere[1], fullWhere[2], border, others, byType);
            }
            // TEMP measurement: the far shell's columns and vanilla's holder count.
            MaxYMod.LOGGER.info("VIEWWALK shell: farShellColumns={} holders={} pendingUnloads={}",
                    runtime == null ? -1 : runtime.farShellColumnsForMeasure(),
                    ((com.maxy.mixin.ChunkMapStopAccessor) (Object) walkPlayer.serverLevel().getChunkSource().chunkMap)
                            .maxy$updatingChunkMap().size(),
                    ((com.maxy.mixin.ChunkMapStopAccessor) (Object) walkPlayer.serverLevel().getChunkSource().chunkMap)
                            .maxy$pendingUnloads().size());
            // TEMP measurement: the holders outside every player's view, and the parked late writes.
            MaxYMod.LOGGER.info("VIEWWALK holders: {} parkedLateWrites={}", holderCensus(walkPlayer.serverLevel(), runtime, walkPlayer.blockPosition().getY() >> 4),
                    runtime == null ? -1 : runtime.parkedLateWriteCount());
            // TEMP: absolute main-thread ms per tick over the last 20 ticks (save hook, visibility search).
            long saveNanos = com.maxy.section.MaxYMeasure.SAVE_NANOS.get();
            long saveCount = com.maxy.section.MaxYMeasure.SAVE_COUNT.get();
            long searchNanos = com.maxy.section.MaxYMeasure.SEARCH_NANOS.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick save={} saves/tick={} search={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (saveNanos - walkSaveNanosAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (saveCount - walkSaveCountAtLast) / 20.0),
                    String.format(java.util.Locale.ROOT, "%.2f", (searchNanos - walkSearchNanosAtLast) / 1e6 / 20));
            walkSaveNanosAtLast = saveNanos;
            walkSaveCountAtLast = saveCount;
            walkSearchNanosAtLast = searchNanos;
            long tickServerNanos = com.maxy.section.MaxYMeasure.TICK_SERVER_NANOS.get();
            long waitNanos = com.maxy.section.MaxYMeasure.WAIT_NANOS.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick tickServer={} wait={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (tickServerNanos - walkTickServerAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (waitNanos - walkWaitAtLast) / 1e6 / 20));
            walkTickServerAtLast = tickServerNanos;
            walkWaitAtLast = waitNanos;
            long maxyTick = com.maxy.section.MaxYMeasure.MAXY_TICK_NANOS.get();
            long levelTick = com.maxy.section.MaxYMeasure.LEVEL_TICK_NANOS.get();
            long chunkTick = com.maxy.section.MaxYMeasure.CHUNK_TICK_NANOS.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick maxyTick={} levelTick={} chunkTick={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (maxyTick - walkMaxyTickAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (levelTick - walkLevelTickAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (chunkTick - walkChunkTickAtLast) / 1e6 / 20));
            walkMaxyTickAtLast = maxyTick;
            walkLevelTickAtLast = levelTick;
            walkChunkTickAtLast = chunkTick;
            long tickChunks = com.maxy.section.MaxYMeasure.TICK_CHUNKS_NANOS.get();
            long distance = com.maxy.section.MaxYMeasure.DISTANCE_UPDATE_NANOS.get();
            long chunkMap = com.maxy.section.MaxYMeasure.CHUNK_MAP_TICK_NANOS.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick tickChunks={} distanceUpdates={} chunkMapTick={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (tickChunks - walkTickChunksAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (distance - walkDistanceAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (chunkMap - walkChunkMapAtLast) / 1e6 / 20));
            walkTickChunksAtLast = tickChunks;
            walkDistanceAtLast = distance;
            walkChunkMapAtLast = chunkMap;
            long unloadNanos = com.maxy.section.MaxYMeasure.UNLOAD_NANOS.get();
            long unloadCount = com.maxy.section.MaxYMeasure.UNLOAD_COUNT.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick maxyChunkUnload={} unloads/tick={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (unloadNanos - walkUnloadNanosAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (unloadCount - walkUnloadCountAtLast) / 20.0));
            walkUnloadNanosAtLast = unloadNanos;
            walkUnloadCountAtLast = unloadCount;
            long processUnloads = com.maxy.section.MaxYMeasure.PROCESS_UNLOADS_NANOS.get();
            long saveIfNeeded = com.maxy.section.MaxYMeasure.SAVE_IF_NEEDED_NANOS.get();
            long levelUnload = com.maxy.section.MaxYMeasure.LEVEL_UNLOAD_NANOS.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick processUnloads={} saveIfNeeded={} levelUnload={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (processUnloads - walkProcessUnloadsAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (saveIfNeeded - walkSaveIfNeededAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (levelUnload - walkLevelUnloadAtLast) / 1e6 / 20));
            walkProcessUnloadsAtLast = processUnloads;
            walkSaveIfNeededAtLast = saveIfNeeded;
            walkLevelUnloadAtLast = levelUnload;
            long runnableNanos = com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_NANOS.get();
            long runnableCount = com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_COUNT.get();
            MaxYMod.LOGGER.info("VIEWWALK ms/tick unloadRunnables={} runnables/tick={}",
                    String.format(java.util.Locale.ROOT, "%.2f", (runnableNanos - walkRunnableNanosAtLast) / 1e6 / 20),
                    String.format(java.util.Locale.ROOT, "%.2f", (runnableCount - walkRunnableCountAtLast) / 20.0));
            walkRunnableNanosAtLast = runnableNanos;
            walkRunnableCountAtLast = runnableCount;
            long scheduleCalls = com.maxy.section.MaxYMeasure.SCHEDULE_UNLOAD_CALLS.get();
            long notReady = com.maxy.section.MaxYMeasure.NOT_READY_CALLS.get();
            MaxYMod.LOGGER.info("VIEWWALK scheduleUnload/tick={} notReady/tick={}",
                    String.format(java.util.Locale.ROOT, "%.1f", (scheduleCalls - walkScheduleCallsAtLast) / 20.0),
                    String.format(java.util.Locale.ROOT, "%.1f", (notReady - walkNotReadyAtLast) / 20.0));
            walkScheduleCallsAtLast = scheduleCalls;
            walkNotReadyAtLast = notReady;
            // TEMP: the three most frequent generation-reference acquirers so far.
            String topCallers = com.maxy.section.MaxYMeasure.ACQUIRE_CALLERS.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()))
                    .limit(3)
                    .map(e -> e.getValue().get() + " " + e.getKey())
                    .collect(java.util.stream.Collectors.joining(" | "));
            MaxYMod.LOGGER.info("VIEWWALK acquirers: {}", topCallers);
            // TEMP: structure state of the columns outside every view.
            if (runtime != null) {
                MaxYMod.LOGGER.info("VIEWWALK orphans: {}", runtime.orphanState());
            }
            MaxYMod.LOGGER.info("VIEWWALK liveTasks: {}", com.maxy.section.MaxYMeasure.describeLive());
            if (runtime != null) {
                MaxYMod.LOGGER.info("VIEWWALK liveTaskState:{}", runtime.liveTaskState());
            }
            if (runtime != null) {
                MaxYMod.LOGGER.info("VIEWWALK mainQueue: {}", runtime.mainQueueState());
            }
            // TEMP: which chunks this window's light notifications target: visible, not visible (by ticket level), or absent.
            // Classified here on the main thread at the end of the window, so the chunk map state is the current one.
            net.minecraft.server.level.ChunkMap lightChunkMap =
                    ((net.minecraft.server.level.ServerChunkCache) walkPlayer.serverLevel().getChunkSource()).chunkMap;
            com.maxy.mixin.ChunkMapStopAccessor lightAccess = (com.maxy.mixin.ChunkMapStopAccessor) (Object) lightChunkMap;
            long lightChunks = 0;
            long lightVisible = 0;
            long lightUpdating = 0;
            long lightAbsent = 0;
            long[] lightByLevel = new long[64];
            for (java.util.Map.Entry<Long, Long> entry : com.maxy.section.MaxYMeasure.drainLight().entrySet()) {
                long count = entry.getValue();
                lightChunks++;
                if (lightAccess.maxy$visibleHolder(entry.getKey()) != null) {
                    lightVisible += count;
                } else {
                    net.minecraft.server.level.ChunkHolder updating = lightAccess.maxy$updatingHolder(entry.getKey());
                    if (updating != null) {
                        lightUpdating += count;
                        lightByLevel[Math.min(63, Math.max(0, updating.getTicketLevel()))] += count;
                    } else {
                        lightAbsent += count;
                    }
                }
            }
            StringBuilder lightLevels = new StringBuilder();
            for (int level = 0; level < 64; level++) {
                if (lightByLevel[level] > 0) {
                    lightLevels.append(level).append('=').append(lightByLevel[level]).append(' ');
                }
            }
            MaxYMod.LOGGER.info("VIEWWALK light window: chunks={} visible={} updating={} absent={} updatingByTicketLevel: {}",
                    lightChunks, lightVisible, lightUpdating, lightAbsent, lightLevels.toString().trim());
            MaxYMod.LOGGER.info("VIEWWALK revive cumulative: ticketAdds={} revivingAdds={} spinRevived={} spinPending={}",
                    com.maxy.section.MaxYMeasure.TICKET_ADDED.get(), com.maxy.section.MaxYMeasure.TICKET_REVIVES.get(),
                    com.maxy.section.MaxYMeasure.SPIN_REVIVED.get(), com.maxy.section.MaxYMeasure.SPIN_PENDING.get());
            StringBuilder reviveLevels = new StringBuilder();
            for (int level = 0; level < 64; level++) {
                long revived = com.maxy.section.MaxYMeasure.REVIVE_BY_LEVEL.get(level);
                if (revived > 0) {
                    reviveLevels.append(level).append('=').append(revived).append(' ');
                }
            }
            MaxYMod.LOGGER.info("VIEWWALK revived (distance update) cumulative={} byNewLevel: {} | ownTicket={} neighbourTicket={} noMaxyTicket={} noRuntime={}",
                    com.maxy.section.MaxYMeasure.REVIVE_TOTAL.get(), reviveLevels.toString().trim(),
                    com.maxy.section.MaxYMeasure.REVIVE_RELATION.get(0), com.maxy.section.MaxYMeasure.REVIVE_RELATION.get(1),
                    com.maxy.section.MaxYMeasure.REVIVE_RELATION.get(2), com.maxy.section.MaxYMeasure.REVIVE_RELATION.get(3));
            StringBuilder maxyDelta = new StringBuilder();
            for (int delta = 0; delta <= 8; delta++) {
                maxyDelta.append(delta).append('=').append(com.maxy.section.MaxYMeasure.REVIVE_MAXY_DELTA.get(delta)).append(' ');
            }
            MaxYMod.LOGGER.info("VIEWWALK revive vs MaxY level: noMaxyTickets={} maxyEqualsRevive={} maxyHigher={} maxyLower={} | maxyMinusRevive: {}",
                    com.maxy.section.MaxYMeasure.REVIVE_MAXY.get(0), com.maxy.section.MaxYMeasure.REVIVE_MAXY.get(1),
                    com.maxy.section.MaxYMeasure.REVIVE_MAXY.get(2), com.maxy.section.MaxYMeasure.REVIVE_MAXY.get(3),
                    maxyDelta.toString().trim());
            StringBuilder bindRef = new StringBuilder();
            StringBuilder bindStart = new StringBuilder();
            for (int bindDistance = 0; bindDistance <= 8; bindDistance++) {
                bindRef.append(bindDistance).append('=').append(com.maxy.section.MaxYMeasure.REVIVE_BIND_REF.get(bindDistance)).append(' ');
                bindStart.append(bindDistance).append('=').append(com.maxy.section.MaxYMeasure.REVIVE_BIND_START.get(bindDistance)).append(' ');
            }
            MaxYMod.LOGGER.info("VIEWWALK revive binding (levels ref={} start={}): byRefDistance: {} | byStartDistance: {}",
                    net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_REFERENCES),
                    net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS),
                    bindRef.toString().trim(), bindStart.toString().trim());
            StringBuilder sorterBatches = new StringBuilder();
            for (java.util.Map.Entry<String, long[]> batch : com.maxy.section.MaxYMeasure.SORTER_BATCHES.entrySet()) {
                long[] totals = batch.getValue();
                synchronized (totals) {
                    sorterBatches.append(batch.getKey()).append(" n=").append(totals[0]).append(" meanMs=")
                            .append(String.format(java.util.Locale.ROOT, "%.2f", totals[0] == 0 ? 0.0 : totals[1] / 1e6 / totals[0]))
                            .append(" | ");
                }
            }
            MaxYMod.LOGGER.info("VIEWWALK sorterBatches (cumulative): {}", sorterBatches);
            // TEMP: real elapsed time measured at the code boundaries (cumulative).
            long fullBodyN = com.maxy.section.MaxYMeasure.FULL_BODY_N.get();
            long fullBodyNs = com.maxy.section.MaxYMeasure.FULL_BODY_NS.get();
            MaxYMod.LOGGER.info("VIEWWALK realFullBody cumulative: n={} totalMs={} avgMs={}", fullBodyN,
                    String.format(java.util.Locale.ROOT, "%.1f", fullBodyNs / 1e6),
                    String.format(java.util.Locale.ROOT, "%.3f", fullBodyN == 0 ? 0.0 : fullBodyNs / 1e6 / fullBodyN));
            StringBuilder realTasks = new StringBuilder();
            com.maxy.section.MaxYMeasure.TASK_RUN.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1])).limit(6)
                    .forEach(e -> realTasks.append(e.getKey()).append(" n=").append(e.getValue()[0]).append(" totalMs=")
                            .append(String.format(java.util.Locale.ROOT, "%.1f", e.getValue()[1] / 1e6)).append(" | "));
            MaxYMod.LOGGER.info("VIEWWALK realTasks cumulative (top by total time): {}", realTasks);
            StringBuilder realPrechecks = new StringBuilder();
            com.maxy.section.MaxYMeasure.PRECHECK.forEach((where, totals) -> realPrechecks.append(where).append(" n=")
                    .append(totals[0]).append(" totalMs=").append(String.format(java.util.Locale.ROOT, "%.1f", totals[1] / 1e6))
                    .append(" | "));
            MaxYMod.LOGGER.info("VIEWWALK realPrecheck cumulative: {}", realPrechecks);
            MaxYMod.LOGGER.info("VIEWWALK fullSegments cumulative: {}", com.maxy.section.MaxYMeasure.fullSegmentsReport());
            MaxYMod.LOGGER.info("VIEWWALK chainGaps cumulative: {}", com.maxy.section.MaxYMeasure.chainGapsReport());
            MaxYMod.LOGGER.info("VIEWWALK fullWaitPops cumulative: {}", com.maxy.section.MaxYMeasure.fullWaitPopsReport());
            MaxYMod.LOGGER.info("VIEWWALK mainSubmits cumulative: {}", com.maxy.section.MaxYMeasure.mainSubmitsReport());
            MaxYMod.LOGGER.info("VIEWWALK executorPolls cumulative: {}", com.maxy.section.MaxYMeasure.pollReport());
            MaxYMod.LOGGER.info("VIEWWALK pollGaps cumulative: {}", com.maxy.section.MaxYMeasure.pollGapReport());
            MaxYMod.LOGGER.info("VIEWWALK superseded cancelled cumulative={}", com.maxy.section.MaxYMeasure.SUPERSEDED_CANCELLED.get());
            MaxYMod.LOGGER.info("VIEWWALK maxyLightOps cumulative: enable={} disable={} check={} | lightUpdates cumulative={}",
                    com.maxy.section.MaxYMeasure.LIGHT_OPS_ENABLE.get(), com.maxy.section.MaxYMeasure.LIGHT_OPS_DISABLE.get(),
                    com.maxy.section.MaxYMeasure.LIGHT_OPS_CHECK.get(), com.maxy.section.MaxYMeasure.LIGHT_UPDATES.get());
            MaxYMod.LOGGER.info("VIEWWALK lightUpdates cumulative={}", com.maxy.section.MaxYMeasure.LIGHT_UPDATES.get());
            MaxYMod.LOGGER.info("VIEWWALK measure fullWait n={} sumNs={} maxNs={} | slack n={} sumNs={} noSlack={} | {}",
                    com.maxy.section.generation.ChunkStatusTimeline.FULL_WAIT_N.get(),
                    com.maxy.section.generation.ChunkStatusTimeline.FULL_WAIT_SUM.get(),
                    com.maxy.section.generation.ChunkStatusTimeline.FULL_WAIT_MAX.get(),
                    com.maxy.section.MaxYMeasure.SLACK_N.get(), com.maxy.section.MaxYMeasure.SLACK_SUM.get(),
                    com.maxy.section.MaxYMeasure.NO_SLACK_N.get(),
                    com.maxy.section.generation.ChunkStatusTimeline.pendingFull());
            MaxYMod.LOGGER.info("VIEWWALK chunkPoll work={} idle={} (per 20 ticks, cumulative)",
                    com.maxy.section.MaxYMeasure.CHUNK_POLL_WORK.get(), com.maxy.section.MaxYMeasure.CHUNK_POLL_IDLE.get());
            // TEMP: the most frequent reasons of empty structure requests.
            MaxYMod.LOGGER.info("VIEWWALK emptyReasons: {}",
                    com.maxy.section.MaxYMeasure.EMPTY_REASONS.entrySet().stream()
                            .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(4)
                            .map(e -> e.getValue().get() + " " + e.getKey()).collect(java.util.stream.Collectors.joining(" || ")));
            // TEMP: generation tasks created and released so far, and the ones still holding claims.
            long tasksCreated = com.maxy.section.MaxYMeasure.GEN_TASKS_CREATED.get();
            long tasksReleased = com.maxy.section.MaxYMeasure.GEN_TASKS_RELEASED.get();
            MaxYMod.LOGGER.info("VIEWWALK genTasks created={} released={} inFlight={}", tasksCreated, tasksReleased,
                    tasksCreated - tasksReleased);
            MaxYMod.LOGGER.info("VIEWWALK taskTargets: {} | callers: {}",
                    com.maxy.section.MaxYMeasure.TASK_TARGETS.entrySet().stream()
                            .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(4)
                            .map(e -> e.getValue().get() + " " + e.getKey()).collect(java.util.stream.Collectors.joining(", ")),
                    com.maxy.section.MaxYMeasure.TASK_CALLERS.entrySet().stream()
                            .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get())).limit(3)
                            .map(e -> e.getValue().get() + " " + e.getKey()).collect(java.util.stream.Collectors.joining(" | ")));
            // TEMP: the holders waiting in pendingUnloads, and why: generation references held, save not done, status.
            if (walkPlayer.serverLevel().getChunkSource() instanceof net.minecraft.server.level.ServerChunkCache cache) {
                com.maxy.mixin.ChunkMapStopAccessor map = (com.maxy.mixin.ChunkMapStopAccessor) cache.chunkMap;
                int refs = 0;
                int notSaved = 0;
                int shown = 0;
                StringBuilder samples = new StringBuilder();
                for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<net.minecraft.server.level.ChunkHolder> e
                        : map.maxy$pendingUnloads().long2ObjectEntrySet()) {
                    net.minecraft.server.level.ChunkHolder h = e.getValue();
                    boolean saveDone = h.getSaveSyncFuture().isDone();
                    if (h.getGenerationRefCount() != 0) {
                        refs++;
                    }
                    if (!saveDone) {
                        notSaved++;
                    }
                    if (shown < 4 && (h.getGenerationRefCount() != 0 || !saveDone)) {
                        shown++;
                        samples.append(String.format(" [%s refs=%d saveDone=%s status=%s ticket=%d]", h.getPos(),
                                h.getGenerationRefCount(), saveDone, h.getLatestStatus(), h.getTicketLevel()));
                    }
                }
                MaxYMod.LOGGER.info("VIEWWALK pendingUnloads={} refs>0={} saveNotDone={}{}",
                        map.maxy$pendingUnloads().size(), refs, notSaved, samples);
            }
            // Chunk level, the same for both pipelines: chunks loaded (LevelChunk) in the square of the view distance.
            int cx = walkPlayer.getBlockX() >> 4;
            int cz = walkPlayer.getBlockZ() >> 4;
            int radius = requestedViewDistance;
            int loaded = 0;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (walkPlayer.serverLevel().getChunkSource().getChunkNow(cx + dx, cz + dz) != null) {
                        loaded++;
                    }
                }
            }
            int total = (2 * radius + 1) * (2 * radius + 1);
            MaxYMod.LOGGER.info("CHUNKFRONT mode={} t={}s x+{} loaded={}/{}", walkVanilla ? "vanilla" : "maxy",
                    elapsed / 20, Math.round(walkX - walkStartX), loaded, total);
        }
        if (now >= walkEndTick && now < idleEndTick && walkPlayer != null && !walkerIdleLogged) {
            walkerIdleLogged = true;
            say("walk finished at x+" + Math.round(walkX - walkStartX) + "; idle phase (walker stays)");
        }
        if (now >= idleEndTick && !walkerLeft) {
            walkerLeft = true;
            removePlayer(walkPlayer);
            say("release phase (walker removed)");
        }
        if (now >= releaseEndTick) {
            walkPlayer = null;
            walking = false;
            restoreWalkPipeline();
            MaxYMod.LOGGER.info(com.maxy.section.MaxYMeasure.summary()); // TEMP measurement
            for (String line : com.maxy.section.generation.ChunkStatusTimeline.report()) { // TEMP measurement
                MaxYMod.LOGGER.info("TIMELINE {}", line);
            }
            say("done");
        }
    }

    /** Vanilla pipeline for the walk: MaxY's generation off (Config.p3Enabled reads maxy.forceVanilla per call). */
    private static boolean walkVanilla;
    private static String savedForceVanilla;

    private static void setWalkPipeline(boolean vanilla) {
        walkVanilla = vanilla;
        if (vanilla) {
            savedForceVanilla = System.getProperty("maxy.forceVanilla");
            System.setProperty("maxy.forceVanilla", "true");
        }
    }

    private static void restoreWalkPipeline() {
        if (!walkVanilla) {
            return;
        }
        if (savedForceVanilla == null) {
            System.clearProperty("maxy.forceVanilla");
        } else {
            System.setProperty("maxy.forceVanilla", savedForceVanilla);
        }
        walkVanilla = false;
    }

    /** TEMP measurement (holder census): holders outside every player's view, by distance, level, tickets and state. */
    private static String holderCensus(ServerLevel level, com.maxy.section.SectionRuntime runtime, int walkerSectionY) {
        // TEMP: vanilla's ticket tracker (the level it computes per column) and its pending updates, by reflection.
        Object ticketTracker = null;
        java.lang.reflect.Method trackerLevel = null;
        java.lang.reflect.Method trackerQueue = null;
        try {
            java.lang.reflect.Field trackerField = net.minecraft.server.level.DistanceManager.class.getDeclaredField("ticketTracker");
            trackerField.setAccessible(true);
            ticketTracker = trackerField.get(((com.maxy.mixin.ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager());
            trackerLevel = ticketTracker.getClass().getDeclaredMethod("getLevel", long.class);
            trackerLevel.setAccessible(true);
            trackerQueue = ticketTracker.getClass().getMethod("getQueueSize");
            trackerQueue.setAccessible(true);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            ticketTracker = null;
        }
        final Object tracker = ticketTracker;
        final java.lang.reflect.Method levelOf = trackerLevel;
        int trackerQueueSize = -1;
        if (tracker != null) {
            try {
                trackerQueueSize = (int) trackerQueue.invoke(tracker);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                trackerQueueSize = -2;
            }
        }
        java.util.Map<String, Integer> trackerRelation = new java.util.TreeMap<>();
        net.minecraft.server.level.ChunkMap chunkMap = level.getChunkSource().chunkMap;
        net.minecraft.server.level.DistanceManager distance = ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>>> tickets =
                ((com.maxy.mixin.DistanceManagerTicketsAccessor) distance).maxy$tickets();
        java.util.List<net.minecraft.world.level.ChunkPos> players = new java.util.ArrayList<>();
        for (ServerPlayer player : level.players()) {
            players.add(player.chunkPosition());
        }
        // Pending deferred writes by column (their target sections), and the holders' columns.
        java.util.Map<Long, Integer> writesByColumn = runtime == null ? java.util.Map.of() : runtime.pendingWritesByColumnForMeasure();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet holderKeys = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        long writesViewed = 0;
        String sampleHistory = "";
        long writesStale = 0;
        int viewed = 0;
        int stale = 0;
        java.util.Map<String, Integer> signatures = new java.util.HashMap<>();
        for (net.minecraft.server.level.ChunkHolder holder : ((com.maxy.mixin.ChunkMapStopAccessor) (Object) chunkMap).maxy$updatingChunkMap().values()) {
            net.minecraft.world.level.ChunkPos at = holder.getPos();
            holderKeys.add(at.toLong());
            int nearest = Integer.MAX_VALUE;
            for (net.minecraft.world.level.ChunkPos player : players) {
                nearest = Math.min(nearest, at.getChessboardDistance(player));
            }
            if (nearest <= 34) {
                viewed++;
                writesViewed += writesByColumn.getOrDefault(at.toLong(), 0);
                continue;
            }
            stale++;
            long key = at.toLong();
            writesStale += writesByColumn.getOrDefault(key, 0);
            net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>> set = tickets.get(key);
            java.util.TreeSet<String> names = new java.util.TreeSet<>();
            if (set != null) {
                for (net.minecraft.server.level.Ticket<?> ticket : set) {
                    names.add(ticket.getType().toString() + "@" + ticket.getTicketLevel());
                }
            }
            // The nearest column (within 8 chunks, the propagation reach) that holds a ticket, and that ticket.
            String nearestTicket = "none";
            search:
            for (int ring = 0; ring <= 8; ring++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                            continue;
                        }
                        net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>> nearSet =
                                tickets.get(net.minecraft.world.level.ChunkPos.asLong(at.x + dx, at.z + dz));
                        if (nearSet != null && !nearSet.isEmpty()) {
                            java.util.TreeSet<String> ns = new java.util.TreeSet<>();
                            for (net.minecraft.server.level.Ticket<?> ticket : nearSet) {
                                ns.add(ticket.getType().toString() + "@" + ticket.getTicketLevel());
                            }
                            nearestTicket = "d" + ring + " " + String.join(",", ns);
                            break search;
                        }
                    }
                }
            }
            String distanceBucket = nearest <= 60 ? "d<=60" : nearest <= 120 ? "d<=120" : "d>120";
            boolean pending = ((com.maxy.mixin.ChunkMapStopAccessor) (Object) chunkMap).maxy$pendingUnloads().containsKey(key);
            String line = distanceBucket + " L" + holder.getTicketLevel() + " self["
                    + (names.isEmpty() ? "none" : String.join(",", names)) + "] nearest=" + nearestTicket + " "
                    + (pending ? "pending" : "-") + " " + (holder.isReadyForSaving() ? "ready" : "busy");
            signatures.merge(line, 1, Integer::sum);
            if (sampleHistory.isEmpty() && "none".equals(nearestTicket)) {
                sampleHistory = " | sample " + at + " L" + holder.getTicketLevel() + ": " + com.maxy.section.TicketLog.describe(key);
            }
            int trackedLevel = -1;
            if (levelOf != null) {
                try {
                    trackedLevel = (int) levelOf.invoke(tracker, key);
                } catch (ReflectiveOperationException | RuntimeException failure) {
                    trackedLevel = -2;
                }
            }
            trackerRelation.merge("trackerLevel" + (trackedLevel == holder.getTicketLevel() ? "=holder" : "!=holder")
                    + " queueLevel" + (holder.getQueueLevel() == holder.getTicketLevel() ? "=holder" : "!=holder")
                    + " tracked=" + (trackedLevel >= 45 ? "45+" : String.valueOf(trackedLevel)), 1, Integer::sum);
        }
        long writesNoHolder = 0;
        for (java.util.Map.Entry<Long, Integer> column : writesByColumn.entrySet()) {
            if (!holderKeys.contains(column.getKey().longValue())) {
                writesNoHolder += column.getValue();
            }
        }
        int playerTicketsFar = 0;
        int playerTickets = 0;
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>>> column : tickets.long2ObjectEntrySet()) {
            net.minecraft.world.level.ChunkPos at = new net.minecraft.world.level.ChunkPos(column.getLongKey());
            for (net.minecraft.server.level.Ticket<?> ticket : column.getValue()) {
                if (ticket.getType().toString().equals("player")) {
                    playerTickets++;
                    int near = Integer.MAX_VALUE;
                    for (net.minecraft.world.level.ChunkPos player : players) {
                        near = Math.min(near, at.getChessboardDistance(player));
                    }
                    if (near > 34) {
                        playerTicketsFar++;
                    }
                }
            }
        }
        java.util.Map<String, Integer> ticketCounts = new java.util.TreeMap<>();
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>>> column : tickets.long2ObjectEntrySet()) {
            for (net.minecraft.server.level.Ticket<?> ticket : column.getValue()) {
                ticketCounts.merge(ticket.getType() + "@" + ticket.getTicketLevel(), 1, Integer::sum);
            }
        }
        StringBuilder text = new StringBuilder("viewed=" + viewed + " stale=" + stale
                + " writes[viewedCols=" + writesViewed + " staleCols=" + writesStale + " noHolderCols=" + writesNoHolder + "]");
        signatures.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(12)
                .forEach(entry -> text.append(" | ").append(entry.getValue()).append("x ").append(entry.getKey()));
        text.append(" | ticketTypes=").append(ticketCounts).append(" playerTickets=").append(playerTickets).append(" farFromAllPlayers=").append(playerTicketsFar);
        text.append(" | trackerQueue=").append(trackerQueueSize).append(sampleHistory).append(com.maxy.section.TicketLog.audit(distance, trackerQueueSize, chunkMap)).append(" | ").append(com.maxy.section.TicketLog.offThreadReport()).append(" | ").append(com.maxy.section.TicketLog.reentrantReport());
        trackerRelation.forEach((key, count) -> text.append(" | ").append(count).append("x ").append(key));
        text.append(" | ").append(runtime == null ? "" : runtime.pendingSectionStatsForMeasure(walkerSectionY));
        return text.toString();
    }
}
