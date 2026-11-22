package com.maxy.selftest;

import java.nio.charset.StandardCharsets;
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
 * Server-side check of the view rings with a real player object: a fake player is placed in the
 * level with the given view distance, and the server's own per-tick view update drives everything.
 * It reports the holders of each ring until they stop changing, then checks the invariants:
 * the inner ring is fully loaded, the outer holders are exactly the sections the visibility search
 * reaches, generation spread into the outer ring, and every far column's surface range was known.
 *
 * <p>Output lines start with {@code VIEWTEST}. Run {@code /maxy viewtest <x> <z> <viewDistance>}.</p>
 */
public final class MaxYViewTest {
    /** Ticks after which an unfinished run fails. */
    private static final long MAX_TICKS = 12_000L;
    /** Ticks without any change in the counts before the run is judged. */
    private static final long STABLE_TICKS = 400L;
    private static final long REPORT_TICKS = 200L;

    private static boolean running;
    private static MinecraftServer server;
    private static ServerLevel level;
    private static SectionRuntime runtime;
    private static ServerPlayer player;
    private static UUID viewId;
    private static CommandSourceStack feedback;
    private static long startTick;
    private static long lastChangeTick;
    private static long lastReportTick;
    private static String lastSignature = "";
    private static SectionRuntime.ViewReport lastReport;

    private MaxYViewTest() {
    }

    public static int start(CommandSourceStack source, int blockX, int blockZ, int viewDistance) {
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
        serverLevel.getChunk(blockX >> 4, blockZ >> 4);
        int y = serverLevel.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ) + 1;
        GameProfile profile = new GameProfile(
                UUID.nameUUIDFromBytes("maxy-viewtest".getBytes(StandardCharsets.UTF_8)), "MaxYViewTest");
        FakePlayer fake = FakePlayerFactory.get(serverLevel, profile);
        // The server's own per-tick update reads the requested view distance: set the real option.
        // FakePlayer overrides updateOptions with a no-op: set the field the server reads.
        setRequestedViewDistance(fake, viewDistance);
        fake.setPos(blockX + 0.5D, y, blockZ + 0.5D);
        serverLevel.addNewPlayer(fake);

        server = source.getServer();
        level = serverLevel;
        runtime = sectionRuntime;
        player = fake;
        viewId = fake.getUUID();
        feedback = source;
        startTick = server.getTickCount();
        lastChangeTick = startTick;
        lastReportTick = startTick;
        lastSignature = "";
        lastReport = null;
        running = true;
        say("start at " + blockX + " " + y + " " + blockZ + " viewDistance=" + viewDistance
                + " player in level=" + level.players().contains(fake));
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
            finish("exception " + exception);
        }
    }

    private static void step() {
        long now = server.getTickCount();
        SectionRuntime.ViewReport report = runtime.viewReport(viewId);
        if (report == null) {
            finish("the player's view disappeared");
            return;
        }
        String signature = report.innerLoaded() + "/" + report.outerHolders() + "/" + report.outerLoaded()
                + "/" + report.visibleOuter() + "/" + report.farHolders() + "/" + report.farLoaded()
                + "/" + report.pendingFarColumns();
        if (!signature.equals(lastSignature)) {
            lastSignature = signature;
            lastChangeTick = now;
        }
        lastReport = report;
        if (now - lastReportTick >= REPORT_TICKS) {
            lastReportTick = now;
            say("t=" + (now - startTick) + " inner=" + report.innerLoaded() + "/" + report.innerTotal()
                    + " outer(holders/loaded/visible/cells)=" + report.outerHolders() + "/" + report.outerLoaded()
                    + "/" + report.visibleOuter() + "/" + report.outerRingCells()
                    + " far(holders/loaded/pendingColumns)=" + report.farHolders() + "/" + report.farLoaded()
                    + "/" + report.pendingFarColumns());
        }
        if (now - startTick > MAX_TICKS) {
            finish("timeout after " + MAX_TICKS + " ticks");
        } else if (now - lastChangeTick >= STABLE_TICKS && report.pendingFarColumns() == 0) {
            finish(null);
        }
    }

    private static void finish(String failure) {
        String result;
        if (failure != null) {
            result = "FAIL " + failure;
        } else {
            result = check(lastReport);
        }
        SectionRuntime.ViewReport report = lastReport;
        if (report != null) {
            say("final inner=" + report.innerLoaded() + "/" + report.innerTotal()
                    + " outerHolders=" + report.outerHolders() + " outerLoaded=" + report.outerLoaded()
                    + " visibleOuter=" + report.visibleOuter() + " farHolders=" + report.farHolders()
                    + " farLoaded=" + report.farLoaded());
        }
        say("result=" + result);
        running = false;
        runtime.removeView(viewId);
        level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
    }

    /** The invariants of a settled view: each one that fails is named. */
    private static String check(SectionRuntime.ViewReport report) {
        if (report == null) {
            return "FAIL no view report";
        }
        if (report.innerTotal() == 0 || report.innerLoaded() != report.innerTotal()) {
            return "FAIL inner ring incomplete: " + report.innerLoaded() + "/" + report.innerTotal();
        }
        if (report.outerHolders() != report.visibleOuter()) {
            return "FAIL outer holders (" + report.outerHolders() + ") differ from the visible outer sections ("
                    + report.visibleOuter() + ")";
        }
        if (report.outerLoaded() == 0) {
            return "FAIL generation did not spread into the outer ring";
        }
        if (report.outerLoaded() != report.outerHolders()) {
            return "FAIL outer holders not loaded: " + report.outerLoaded() + "/" + report.outerHolders();
        }
        if (report.farHolders() == 0) {
            return "FAIL no far-ring holders";
        }
        if (report.farLoaded() != report.farHolders()) {
            return "FAIL far holders not loaded: " + report.farLoaded() + "/" + report.farHolders();
        }
        if (report.pendingFarColumns() != 0) {
            return "FAIL far columns still pending";
        }
        return "PASS";
    }

    private static void setRequestedViewDistance(ServerPlayer target, int viewDistance) {
        try {
            java.lang.reflect.Field field = ServerPlayer.class.getDeclaredField("requestedViewDistance");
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
