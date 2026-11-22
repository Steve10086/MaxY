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
 */
public final class MaxYViewTest {
    /** Ticks after which an unfinished run fails. */
    private static final long MAX_TICKS = 20_000L;
    /** Ticks without any change before a phase is judged. */
    private static final long STABLE_TICKS = 400L;
    private static final long REPORT_TICKS = 300L;

    private enum Phase {
        SETTLE, AFTER_FIRST_LEFT, AFTER_ALL_LEFT, DONE
    }

    private static boolean running;
    private static MinecraftServer server;
    private static ServerLevel level;
    private static SectionRuntime runtime;
    private static final List<ServerPlayer> PLAYERS = new ArrayList<>();
    private static CommandSourceStack feedback;
    private static Phase phase = Phase.DONE;
    private static long startTick;
    private static long lastChangeTick;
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
        FAILURES.clear();
        for (int index = 0; index < players; index++) {
            int x = blockX + index * spacingBlocks;
            serverLevel.getChunk(x >> 4, blockZ >> 4);
            int y = serverLevel.getHeight(Heightmap.Types.WORLD_SURFACE, x, blockZ) + 1;
            GameProfile profile = new GameProfile(
                    UUID.nameUUIDFromBytes(("maxy-viewtest-" + index).getBytes(StandardCharsets.UTF_8)),
                    "MaxYView" + index);
            FakePlayer fake = FakePlayerFactory.get(serverLevel, profile);
            // FakePlayer overrides updateOptions with a no-op: set the field the server reads.
            setRequestedViewDistance(fake, viewDistance);
            fake.setPos(x + 0.5D, y, blockZ + 0.5D);
            serverLevel.addNewPlayer(fake);
            PLAYERS.add(fake);
        }
        feedback = source;
        phase = Phase.SETTLE;
        startTick = server.getTickCount();
        lastChangeTick = startTick;
        lastReportTick = startTick;
        lastSignature = "";
        running = true;
        say("start players=" + players + " spacing=" + spacingBlocks + " viewDistance=" + viewDistance
                + " at " + blockX + "," + blockZ);
        return 1;
    }

    public static void onServerTick(ServerTickEvent.Post event) {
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
                if (sharing.holderPositions() != 0 || sharing.columnsHeld() != 0
                        || sharing.membershipMismatches() != 0 || sharing.columnRefMismatches() != 0) {
                    fail("shared-holder bookkeeping is not empty after every player left: holders="
                            + sharing.holderPositions() + " columns=" + sharing.columnsHeld()
                            + " mismatches=" + sharing.membershipMismatches() + "/"
                            + sharing.columnRefMismatches());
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
            if (report.outerHolders() == 0 || report.outerLoaded() != report.outerHolders()) {
                fail(label + ": outer holders not loaded " + report.outerLoaded() + "/" + report.outerHolders());
            }
            if (report.farHolders() == 0 || report.farLoaded() != report.farHolders()) {
                fail(label + ": far holders not loaded " + report.farLoaded() + "/" + report.farHolders());
            }
        }
        SectionRuntime.SharingReport sharing = runtime.sharingReport();
        if (sharing.membershipMismatches() != 0) {
            fail(label + ": " + sharing.membershipMismatches() + " holder records disagree with the views");
        }
        if (sharing.columnRefMismatches() != 0) {
            fail(label + ": " + sharing.columnRefMismatches() + " column reference counts disagree");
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
                + " columns=" + sharing.columnsHeld() + " mismatches=" + sharing.membershipMismatches()
                + "/" + sharing.columnRefMismatches() + "]";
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
}
