package com.maxy.selftest;

import java.util.ArrayList;
import java.util.List;

import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * In-game check of CARVERS persistence. Section {@code baseY} is generated to FEATURES, which leaves
 * {@code baseY + 1} (its vertical neighbour) as a CARVERS snapshot in the window. The column then
 * unloads (CARVERS snapshots are written), reloads (they are restored), and section {@code baseY + 1}
 * runs FEATURES from them.
 *
 * <p>Each run prints {@code CARVERTEST} lines: the snapshot hash before the unload, the hash after
 * the reload (must match when persistence is on), and the hash of the finished section. Run it on a
 * world with persistence on and on an identical world with {@code -Dmaxy.carverPersistence=false}:
 * the finished-section hashes must match, because one run restored the snapshot and the other
 * regenerated it.</p>
 */
public final class MaxYCarverTest {
    /** Ticks a phase may take before the run fails. */
    private static final long PHASE_TIMEOUT_TICKS = 2400;
    /** Ticks to let the unload event finish after the chunk has left the cache. */
    private static final long SETTLE_TICKS = 40;
    private static long settleUntil;

    private enum Phase {
        AWAIT_BASE, CHECK_SNAPSHOT, UNLOAD, RELOAD, CHECK_RESTORE, AWAIT_TARGET, DONE
    }

    private static boolean running;
    private static MinecraftServer server;
    private static ServerLevel level;
    private static SectionRuntime runtime;
    private static ChunkPos column;
    private static int baseY;
    private static int targetY;
    private static Phase phase;
    private static long deadline;
    private static boolean persisted;
    private static String snapshotBefore;
    private static String snapshotAfter;
    private static String finished;
    /** Block state ids of the CARVERS snapshot, to count what FEATURES changed. */
    private static int[] snapshotStates;
    private static int changed = -1;
    private static final List<String> FAILURES = new ArrayList<>();
    private static CommandSourceStack feedback;

    private MaxYCarverTest() {
    }

    public static int start(CommandSourceStack source, int chunkX, int chunkZ, int sectionY) {
        if (running) {
            source.sendFailure(Component.literal("CARVERTEST already running"));
            return 0;
        }
        ServerLevel serverLevel = source.getLevel();
        SectionRuntime sectionRuntime = SectionRuntime.get(serverLevel);
        if (sectionRuntime == null) {
            source.sendFailure(Component.literal("CARVERTEST this level has no section runtime"));
            return 0;
        }
        server = source.getServer();
        level = serverLevel;
        runtime = sectionRuntime;
        column = new ChunkPos(chunkX, chunkZ);
        baseY = sectionY;
        targetY = sectionY + 1;
        persisted = runtime.carverSnapshotsPersisted();
        snapshotBefore = null;
        snapshotAfter = null;
        finished = null;
        snapshotStates = null;
        changed = -1;
        settleUntil = 0L;
        FAILURES.clear();
        feedback = source;
        phase = Phase.AWAIT_BASE;
        deadline = server.getTickCount() + PHASE_TIMEOUT_TICKS;
        level.getChunkSource().addRegionTicket(TicketType.START, column, 0, Unit.INSTANCE);
        running = true;
        say("start persistence=" + (persisted ? "on" : "off") + " column=" + column.x + "," + column.z
                + " base=" + baseY + " target=" + targetY);
        return 1;
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (!running || event.getServer() != server) {
            return;
        }
        try {
            step();
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.error("MaxY carvertest failed", exception);
            fail("exception " + exception);
        }
    }

    private static void step() {
        if (phase != Phase.DONE && server.getTickCount() > deadline) {
            fail("timeout in " + phase);
            return;
        }
        switch (phase) {
            case AWAIT_BASE -> {
                long base = sectionPos(baseY);
                runtime.ensureSectionAccess(base, FullSectionStatus.FULL);
                if (runtime.isSectionLoaded(base)) {
                    phase = Phase.CHECK_SNAPSHOT;
                }
            }
            case CHECK_SNAPSHOT -> {
                if (runtime.isSectionLoaded(sectionPos(targetY))) {
                    fail("target section is already installed before the unload");
                    return;
                }
                LevelChunkSection snapshot = snapshot(targetY);
                if (snapshot == null) {
                    fail("no CARVERS snapshot for section " + targetY + " before the unload");
                    return;
                }
                snapshotBefore = hash(snapshot);
                snapshotStates = ids(snapshot);
                say("H_pre=" + snapshotBefore);
                level.getChunkSource().removeRegionTicket(TicketType.START, column, 0, Unit.INSTANCE);
                phase = Phase.UNLOAD;
                deadline = server.getTickCount() + PHASE_TIMEOUT_TICKS;
            }
            case UNLOAD -> {
                if (level.getChunkSource().hasChunk(column.x, column.z)) {
                    return;
                }
                // The unload event may run a little after the chunk leaves the cache: let it settle.
                if (settleUntil == 0L) {
                    settleUntil = server.getTickCount() + SETTLE_TICKS;
                    return;
                }
                if (server.getTickCount() < settleUntil) {
                    return;
                }
                runtime.flushCarverSnapshots();
                say("column unloaded; window entry of section " + targetY + ": "
                        + runtime.generatedSectionWindow().describe(SectionPos.of(column.x, targetY, column.z)));
                if (snapshot(targetY) != null) {
                    // The unload must drop the snapshot from memory; otherwise a reload proves nothing.
                    fail("the window still holds the CARVERS snapshot after the unload");
                    return;
                }
                say("column unloaded");
                level.getChunkSource().addRegionTicket(TicketType.START, column, 0, Unit.INSTANCE);
                phase = Phase.RELOAD;
                deadline = server.getTickCount() + PHASE_TIMEOUT_TICKS;
            }
            case RELOAD -> {
                level.getChunk(column.x, column.z);
                phase = Phase.CHECK_RESTORE;
            }
            case CHECK_RESTORE -> {
                LevelChunkSection restored = snapshot(targetY);
                if (persisted) {
                    if (restored == null) {
                        fail("the reloaded column did not restore the CARVERS snapshot");
                        return;
                    }
                    snapshotAfter = hash(restored);
                    say("H_restore=" + snapshotAfter);
                    if (!snapshotAfter.equals(snapshotBefore)) {
                        fail("restored snapshot differs from the one written before the unload");
                        return;
                    }
                } else {
                    if (restored != null) {
                        fail("persistence is off but a snapshot was restored");
                        return;
                    }
                    say("H_restore=none (persistence off, regenerated on demand)");
                }
                phase = Phase.AWAIT_TARGET;
                deadline = server.getTickCount() + PHASE_TIMEOUT_TICKS;
            }
            case AWAIT_TARGET -> {
                long target = sectionPos(targetY);
                runtime.ensureSectionAccess(target, FullSectionStatus.FULL);
                if (!runtime.isSectionLoaded(target)) {
                    return;
                }
                LevelChunk chunk = level.getChunk(column.x, column.z);
                LevelChunkSection installed = chunk.getSection(chunk.getSectionIndex(SectionPos.sectionToBlockCoord(targetY)));
                finished = hash(installed);
                int[] finalStates = ids(installed);
                changed = 0;
                for (int index = 0; index < finalStates.length; index++) {
                    if (finalStates[index] != snapshotStates[index]) {
                        changed++;
                    }
                }
                say("F=" + finished + " changedByFeatures=" + changed);
                phase = Phase.DONE;
                finish();
            }
            case DONE -> {
            }
        }
    }

    private static void finish() {
        level.getChunkSource().removeRegionTicket(TicketType.START, column, 0, Unit.INSTANCE);
        String result = FAILURES.isEmpty() ? "PASS" : "FAIL " + FAILURES.get(0);
        if (FAILURES.isEmpty() && changed == 0) {
            // FEATURES left the section as it was: the comparison would prove nothing here.
            result = "INCONCLUSIVE (FEATURES changed no block of this section)";
        }
        say("result=" + result + " persistence=" + (persisted ? "on" : "off")
                + " H_pre=" + snapshotBefore + " H_restore=" + (snapshotAfter == null ? "none" : snapshotAfter)
                + " F=" + finished + " changedByFeatures=" + changed);
        running = false;
    }

    private static void fail(String reason) {
        FAILURES.add(reason);
        say("FAIL " + reason);
        phase = Phase.DONE;
        finish();
    }

    /** The CARVERS snapshot the window holds for a section, or null. */
    private static LevelChunkSection snapshot(int sectionY) {
        return runtime.generatedSectionWindow().getCarversSection(SectionPos.of(column.x, sectionY, column.z));
    }

    private static long sectionPos(int sectionY) {
        return SectionPos.asLong(column.x, sectionY, column.z);
    }

    /** Block state ids of all 4096 positions, in the same fixed order as {@link #hash}. */
    private static int[] ids(LevelChunkSection section) {
        int[] ids = new int[4096];
        int index = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    ids[index++] = Block.getId(section.getBlockState(x, y, z));
                }
            }
        }
        return ids;
    }

    /** Hash of all 4096 block states, in a fixed order. */
    private static String hash(LevelChunkSection section) {
        long hash = 1125899906842597L;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    hash = 31 * hash + Block.getId(state);
                }
            }
        }
        return Long.toHexString(hash);
    }

    private static void say(String text) {
        String line = "CARVERTEST " + text;
        MaxYMod.LOGGER.info(line);
        if (feedback != null) {
            feedback.sendSuccess(() -> Component.literal(line), false);
        }
    }
}
