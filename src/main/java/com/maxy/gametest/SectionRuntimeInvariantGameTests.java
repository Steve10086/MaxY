package com.maxy.gametest;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.SectionWorldgenEntry;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Invariants of the view and shutdown paths that the earlier tests did not check: they looked at one
 * moment, not at what the server does over many ticks. A regression that runs work every tick (or
 * fails a request during shutdown) shows here as a count, not as a timing.
 *
 * <p>Each test has a batch of its own: batches run one after another, but the tests of one batch run side
 * by side and would share the runtime of the level.</p>
 */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionRuntimeInvariantGameTests {
    /** Ticks observed once the view has settled. */
    private static final int IDLE_TICKS = 300;
    /** Ticks without an input change before the view counts as settled. */
    private static final int QUIET_TICKS = 100;
    private static final int MAX_SETTLE_TICKS = 2400;
    /** The chunks of the view stay loaded as a player's view tickets keep them (the test has no player in the level). */
    private static final int VIEW_CHUNK_RADIUS = 2;

    private SectionRuntimeInvariantGameTests() {
    }

    /**
     * The visibility search runs at most every {@link SectionRuntime#VISIBILITY_SEARCH_TICKS} ticks, and a change to
     * its inputs is picked up at the next one (a move: one search within that many ticks).
     */
    @GameTest(template = "empty", batch = "maxyViewInvariant", timeoutTicks = 1200)
    @SuppressWarnings("removal")
    public static void visibilitySearchFollowsInputChangesOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4400, VIEW_CHUNK_RADIUS);
        int sectionY = SectionPos.blockToSectionCoord(origin.getY());
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        // The server's tick moves the view of every player in the level. This player is taken out of the level
        // (it stays in the player list until the end); tickView does for it what the server does each tick.
        level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        try {
            long center = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
            settle(runtime, player, center);

            long searches = runtime.visibilitySearchCount();
            long changes = runtime.visibilityInputChanges();
            for (int tick = 0; tick < IDLE_TICKS; tick++) {
                tickView(runtime, player, center);
            }
            // Searches run at most once per VISIBILITY_SEARCH_TICKS, whether or not anything changed.
            long idleSearches = runtime.visibilitySearchCount() - searches;
            long idleChanges = runtime.visibilityInputChanges() - changes;
            long idleLimit = IDLE_TICKS / SectionRuntime.VISIBILITY_SEARCH_TICKS + 1;
            helper.assertTrue(
                    idleSearches <= idleLimit,
                    "Visibility searches run at most every " + SectionRuntime.VISIBILITY_SEARCH_TICKS + " ticks, but "
                            + idleSearches + " ran in " + IDLE_TICKS + " idle ticks (" + idleChanges + " input changes)");

            // A move is an input change: at least one search runs within VISIBILITY_SEARCH_TICKS
            // ticks (VISIBILITY_SEARCH_TICKS is the upper bound; active disk/far-ring loading may
            // advance visibility faster than 5 ticks).
            long moved = SectionPos.asLong(chunkPos.x + 1, sectionY, chunkPos.z);
            long searchesBeforeMove = runtime.visibilitySearchCount();
            for (int tick = 0; tick < SectionRuntime.VISIBILITY_SEARCH_TICKS; tick++) {
                tickView(runtime, player, moved);
            }
            long moveSearches = runtime.visibilitySearchCount() - searchesBeforeMove;
            helper.assertTrue(
                    moveSearches >= 1,
                    "A moved view must run at least one visibility search within "
                            + SectionRuntime.VISIBILITY_SEARCH_TICKS + " ticks, ran " + moveSearches);

            settle(runtime, player, moved);
            long searchesAfterSettle = runtime.visibilitySearchCount();
            for (int tick = 0; tick < IDLE_TICKS; tick++) {
                tickView(runtime, player, moved);
            }
            long afterMoveSearches = runtime.visibilitySearchCount() - searchesAfterSettle;
            helper.assertTrue(
                    afterMoveSearches <= idleLimit,
                    "After a move the view must go idle again: " + afterMoveSearches + " searches in "
                            + IDLE_TICKS + " ticks, limit " + idleLimit);
        } finally {
            runtime.removeView(player.getUUID());
            level.getServer().getPlayerList().remove(player);
            releaseTestChunk(level, chunkPos, VIEW_CHUNK_RADIUS);
        }
        helper.succeed();
    }

    /**
     * Shutdown (MinecraftServer.stopServer) must not leave a column request waiting: vanilla's stop loop waits for
     * every chunk, and a request that is never answered keeps it running forever (the save-and-quit hang).
     */
    /**
     * A view that steps back and forth over one section boundary holds the same sections on both sides: after the
     * first steps, moving must neither install nor dematerialize any section (the reload oscillation of the far ring
     * boundary). Counted, not timed: installs and dematerializations over ten back-and-forth cycles.
     */
    @GameTest(template = "empty", batch = "maxyViewBoundary", timeoutTicks = 2000)
    @SuppressWarnings("removal")
    public static void viewStepsAcrossBoundaryWithoutReloadingSections(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        // The managed level: the flat fixture's sections are not generated by MaxY, so churn there says nothing about the world.
        ServerLevel tall = level.getServer().getLevel(SectionWorldgenEntry.TALL_DIMENSION);
        if (tall == null) {
            helper.fail("dimension maxy:maxy_tall is not loaded");
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(tall);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(tall, origin, 4700, VIEW_CHUNK_RADIUS);
        int sectionY = SectionPos.blockToSectionCoord(origin.getY());
        // Other tests leave their views in the level's runtime and their players in the level: they would move
        // the holders this check counts. This check starts from none.
        runtime.forgetAllViewsForTest();
        for (ServerPlayer other : java.util.List.copyOf(level.players())) {
            level.removePlayerImmediately(other, Entity.RemovalReason.DISCARDED);
        }
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        // The view distance caps the rings: it must reach the outer ring (distance VIEW_CHUNK_RADIUS + 1 and 2) or there is none.
        // The rings are capped by the server view distance too (updateView): widen it for this check, restore it after.
        int serverViewDistance = level.getServer().getPlayerList().getViewDistance();
        level.getServer().getPlayerList().setViewDistance(Math.max(serverViewDistance, VIEW_CHUNK_RADIUS + 4));
        setRequestedViewDistance(player, VIEW_CHUNK_RADIUS + 2);
        runtime.setClientViewRings(player.getUUID(), VIEW_CHUNK_RADIUS, VIEW_CHUNK_RADIUS + 2, VIEW_CHUNK_RADIUS + 2);
        try {
            long here = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
            long there = SectionPos.asLong(chunkPos.x + 1, sectionY, chunkPos.z);
            settle(runtime, player, here);
            for (int cycle = 0; cycle < 4; cycle++) {
                stepView(runtime, player, there, 5);
                stepView(runtime, player, here, 5);
            }

            long installs = runtime.installCount();
            long dematerializations = runtime.dematerializationCount();
            for (int cycle = 0; cycle < 10; cycle++) {
                stepView(runtime, player, there, 5);
                stepView(runtime, player, here, 5);
            }
            // Only dematerializations count. A section the view holds on both sides of the boundary is never dematerialized
            // by stepping, so a reload (a dematerialization, then an install) shows here. Installs alone are generation
            // that lands while the test steps: the ticks run back to back on this thread, columns generate on worker
            // threads in real time, so settling by ticks cannot wait for them (1 to 20 installs, run to run).
            long churn = runtime.dematerializationCount() - dematerializations;
            helper.assertTrue(
                    churn == 0,
                    "A view stepping back and forth over one boundary must not dematerialize sections (a reload), "
                            + "but did " + churn + " times in ten cycles (installs meanwhile: " + (runtime.installCount() - installs)
                            + ", views in the runtime: " + runtime.viewCountForTest() + ", players: " + level.players().size() + ")");
        } finally {
            runtime.removeView(player.getUUID());
            level.getServer().getPlayerList().remove(player);
            releaseTestChunk(tall, chunkPos, VIEW_CHUNK_RADIUS);
            level.getServer().getPlayerList().setViewDistance(serverViewDistance);
        }
        helper.succeed();
    }

    /**
     * The light data of a chunk packet asks the light engine only for the light sections around the sections a sparse
     * chunk holds (ColumnSections.lightCandidates, ClientboundLevelChunkWithLightPacketMixin). It must answer what
     * vanilla's loop over every light section answers: compared on every chunk of a settled view.
     */
    @GameTest(template = "empty", batch = "maxyViewBoundary", timeoutTicks = 2000)
    @SuppressWarnings("removal")
    public static void lightPacketOfHeldSectionsEqualsFullLoop(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ServerLevel tall = level.getServer().getLevel(SectionWorldgenEntry.TALL_DIMENSION);
        SectionRuntime runtime = tall == null ? null : SectionRuntime.get(tall);
        if (runtime == null) {
            helper.fail("dimension maxy:maxy_tall has no section runtime");
            return;
        }
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(tall, origin, 4900, VIEW_CHUNK_RADIUS);
        runtime.forgetAllViewsForTest();
        for (ServerPlayer other : java.util.List.copyOf(level.players())) {
            level.removePlayerImmediately(other, Entity.RemovalReason.DISCARDED);
        }
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        setRequestedViewDistance(player, VIEW_CHUNK_RADIUS + 2);
        runtime.setClientViewRings(player.getUUID(), VIEW_CHUNK_RADIUS, VIEW_CHUNK_RADIUS + 2, VIEW_CHUNK_RADIUS + 2);
        try {
            long center = SectionPos.asLong(chunkPos.x, SectionPos.blockToSectionCoord(origin.getY()), chunkPos.z);
            settle(runtime, player, center);
            net.minecraft.world.level.lighting.LevelLightEngine engine = tall.getLightEngine();
            // Generation and lighting run in real time on other threads (and partly on this one's executor): wait, at
            // most 30 s, until the view's chunks exist and some of them carry light data.
            for (int round = 0; round < 6000 && !hasLightData(tall, chunkPos, engine); round++) {
                for (int polled = 0; polled < 1000 && level.getServer().pollTask(); polled++) {
                    // the server's queued tasks (chunk steps that run on this thread)
                }
                tickView(runtime, player, center);
                try {
                    Thread.sleep(5);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            int compared = 0;
            int withData = 0;
            for (int dx = -VIEW_CHUNK_RADIUS; dx <= VIEW_CHUNK_RADIUS; dx++) {
                for (int dz = -VIEW_CHUNK_RADIUS; dz <= VIEW_CHUNK_RADIUS; dz++) {
                    net.minecraft.world.level.chunk.LevelChunk chunk = tall.getChunkSource().getChunkNow(chunkPos.x + dx, chunkPos.z + dz);
                    if (chunk == null) {
                        continue;
                    }
                    java.util.BitSet candidates = com.maxy.section.ColumnSections.lightCandidates(chunk, engine);
                    helper.assertTrue(candidates != null, "The chunk at " + chunk.getPos() + " is not sparse");
                    var full = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData(chunk.getPos(), engine, null, null);
                    var held = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData(chunk.getPos(), engine, candidates, candidates);
                    compared++;
                    withData += full.getSkyUpdates().size() + full.getBlockUpdates().size() > 0 ? 1 : 0;
                    helper.assertTrue(full.getSkyYMask().equals(held.getSkyYMask()) && full.getBlockYMask().equals(held.getBlockYMask())
                                    && full.getEmptySkyYMask().equals(held.getEmptySkyYMask())
                                    && full.getEmptyBlockYMask().equals(held.getEmptyBlockYMask()),
                            "Light masks of " + chunk.getPos() + " differ: full sky " + full.getSkyYMask() + " empty " + full.getEmptySkyYMask()
                                    + ", held sky " + held.getSkyYMask() + " empty " + held.getEmptySkyYMask());
                    helper.assertTrue(sameLayers(full.getSkyUpdates(), held.getSkyUpdates()) && sameLayers(full.getBlockUpdates(), held.getBlockUpdates()),
                            "Light layers of " + chunk.getPos() + " differ");
                }
            }
            helper.assertTrue(compared > 0 && withData > 0, "Compared " + compared + " chunks, " + withData + " with light data: nothing was checked");
        } finally {
            runtime.removeView(player.getUUID());
            level.getServer().getPlayerList().remove(player);
            releaseTestChunk(tall, chunkPos, VIEW_CHUNK_RADIUS);
        }
        helper.succeed();
    }

    /** Whether a chunk of the view has any light data in its light sections (the full loop's answer). */
    private static boolean hasLightData(ServerLevel level, ChunkPos center, net.minecraft.world.level.lighting.LevelLightEngine engine) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(center.x + dx, center.z + dz);
                if (chunk != null) {
                    var data = new net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData(chunk.getPos(), engine, null, null);
                    if (!data.getSkyUpdates().isEmpty() || !data.getBlockUpdates().isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean sameLayers(java.util.List<byte[]> first, java.util.List<byte[]> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            if (!java.util.Arrays.equals(first.get(index), second.get(index))) {
                return false;
            }
        }
        return true;
    }

    /** The player's requested view distance (the server reads it for the rings; a fake player's default is 2). */
    private static void setRequestedViewDistance(ServerPlayer player, int viewDistance) {
        try {
            java.lang.reflect.Field field = ServerPlayer.class.getDeclaredField("requestedViewDistance");
            field.setAccessible(true);
            field.setInt(player, viewDistance);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("cannot set the requested view distance", exception);
        }
    }

    /**
     * Vanilla's setBlock reads the chunk with require=true: a block write into a section of the view that is not
     * loaded yet waits for it and lands at once, with its block entity. Before this the write was deferred as a
     * pending world write (in memory) and the chest was absent until a later tick.
     */
    @GameTest(template = "empty", batch = "maxyViewWrite", timeoutTicks = 600)
    @SuppressWarnings("removal")
    public static void blockWriteIntoUnloadedViewSectionLandsAtOnce(GameTestHelper helper) {
        // The managed level (not the flat fixture): its generated sections pass through the light stage a write can meet.
        ServerLevel level = helper.getLevel().getServer().getLevel(SectionWorldgenEntry.TALL_DIMENSION);
        if (level == null) {
            helper.fail("dimension maxy:maxy_tall is not loaded");
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4800, VIEW_CHUNK_RADIUS);
        int sectionY = SectionPos.blockToSectionCoord(origin.getY());
        long centre = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        long target = SectionPos.asLong(chunkPos.x + 2, sectionY, chunkPos.z);
        BlockPos targetPos = new BlockPos(
                SectionPos.sectionToBlockCoord(chunkPos.x + 2) + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                SectionPos.sectionToBlockCoord(chunkPos.z) + 8);
        UUID viewId = UUID.randomUUID();
        try {
            level.getChunk(chunkPos.x + 2, chunkPos.z);
            // The view reaches the target and does not simulate it; the target is not loaded yet.
            runtime.updateView(viewId, centre, VIEW_CHUNK_RADIUS, 0);
            runtime.tick();
            helper.assertFalse(runtime.isSectionLoaded(target), "The target section must not be loaded before the write");
            level.setBlock(targetPos, Blocks.CHEST.defaultBlockState(), 3);
            // The regression this guards: block entities were refused while the section was in its light stage.
            String status = runtime.sectionAccessStatusForTest(target);
            helper.assertTrue("LIGHT_PENDING".equals(status),
                    "The written section must be in its light stage (LIGHT_PENDING) for this test, was " + status);
            helper.assertTrue(
                    level.getBlockEntity(targetPos) instanceof ChestBlockEntity,
                    "A write into an unloaded section of the view must land at once, with its block entity");
        } finally {
            runtime.removeView(viewId);
            releaseTestChunk(level, chunkPos, VIEW_CHUNK_RADIUS);
        }
        helper.succeed();
    }

    /** Ticks a view at one centre for a number of ticks. */
    private static void stepView(SectionRuntime runtime, ServerPlayer player, long center, int ticks) {
        for (int tick = 0; tick < ticks; tick++) {
            tickView(runtime, player, center);
        }
    }

    @GameTest(template = "empty", batch = "maxyShutdownInvariant", timeoutTicks = 200)
    public static void shutdownFailsNewColumnMetadataRequests(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (SectionRuntime.get(level) == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 4500,
                SectionPos.blockToSectionCoord(origin.getZ()) + 4500);
        try {
            SectionRuntime.beginShutdown();
            CompletableFuture<Void> ready = SectionRuntime.prepareColumnMetadataForGeneration(level, chunkPos);
            helper.assertTrue(
                    ready.isCompletedExceptionally(),
                    "While the server is stopping, a column's metadata request must fail at once, not wait");
        } finally {
            SectionRuntime.reopenAfterShutdownForTest();
        }
        helper.succeed();
    }

    /**
     * A column's metadata request that is still queued on the chunk main thread when the server stops must be
     * answered by the stop itself: the stop loop does not run that queue, and the chunk waiting on it would keep
     * the loop (and the save-and-quit) running forever. Found in an in-game save-and-quit, not by a check before it.
     */
    @GameTest(template = "empty", batch = "maxyShutdownQueued", timeoutTicks = 200)
    public static void shutdownAnswersQueuedColumnMetadataPrepares(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (SectionRuntime.get(level) == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 4600,
                SectionPos.blockToSectionCoord(origin.getZ()) + 4600);
        try {
            CompletableFuture<Void> queued = SectionRuntime.prepareColumnMetadataForGeneration(level, chunkPos);
            helper.assertTrue(
                    !queued.isDone(),
                    "A prepare request waits on the chunk main thread, so it must not be answered before the stop");
            SectionRuntime.beginShutdown();
            helper.assertTrue(
                    queued.isCompletedExceptionally(),
                    "The stop must answer a prepare request that is still queued: nothing else runs that queue");
        } finally {
            SectionRuntime.reopenAfterShutdownForTest();
        }
        helper.succeed();
    }

    /**
     * Each stop-loop call (ServerChunkCache.tick with tickChunks false) must run the chunk main thread's queued
     * tasks. Before this, a continuation queued there before the stop (chunk tasks and MaxY's requests both use that
     * queue) stayed queued, and the save-and-quit never finished.
     */
    @GameTest(template = "empty", batch = "maxyStopLoopDrains", timeoutTicks = 200)
    public static void stopLoopRunsQueuedChunkMainThreadTasks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (SectionRuntime.get(level) == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }
        java.util.concurrent.atomic.AtomicBoolean ran = new java.util.concurrent.atomic.AtomicBoolean();
        SectionRuntime.postToChunkMainThreadForTest(level, () -> ran.set(true));
        helper.assertTrue(!ran.get(), "A task on the chunk main thread waits for its executor to be polled");
        level.getChunkSource().tick(() -> true, false);
        helper.assertTrue(ran.get(), "A stop-loop call must run the chunk main thread's queued tasks");
        helper.succeed();
    }

    /** One server tick for a view: what SectionRuntime.tick does for each player of its level. */
    private static void tickView(SectionRuntime runtime, ServerPlayer player, long center) {
        runtime.updateView(player, center);
        runtime.tick();
    }

    /** Ticks until QUIET_TICKS pass with no input change (or the limit): loads and unloads have finished. */
    private static void settle(SectionRuntime runtime, ServerPlayer player, long center) {
        long last = runtime.visibilityInputChanges();
        int quiet = 0;
        for (int tick = 0; tick < MAX_SETTLE_TICKS && quiet < QUIET_TICKS; tick++) {
            tickView(runtime, player, center);
            long now = runtime.visibilityInputChanges();
            quiet = now == last ? quiet + 1 : 0;
            last = now;
        }
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, BlockPos origin, int chunkOffset, int radius) {
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + chunkOffset,
                SectionPos.blockToSectionCoord(origin.getZ()) + chunkOffset);
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, radius, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
        return chunkPos;
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos, int radius) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, radius, Unit.INSTANCE);
    }
}
