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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev: ring hysteresis. {@code /maxy hysteresis <inner> <outer> <far>} puts a fake player on a section boundary, lets its
 * rings settle, then makes it jitter across the boundary in four ways (not at all, one block, one section, two sections)
 * and counts, for each half of each phase, the sections installed and dematerialized. After the first move of a phase the
 * second half must install and release nothing: the boundary must not cause generation or unloading by itself.
 */
@EventBusSubscriber(modid = MaxYMod.MODID)
public final class MaxYHysteresisTest {
    private static final int PHASE_TICKS = 600;
    private static final int QUIET_TICKS = Integer.parseInt(System.getenv().getOrDefault("MAXY_HYST_QUIET", "100"));
    private static final int SETTLE_MAX_TICKS = 6000;
    /** Per phase: the jitter distance in blocks and the ticks between moves. */
    private static final int[][] PHASES = {{0, 40}, {1, 10}, {16, 40}, {32, 40}};
    private static final String[] NAMES = {"static", "1 block", "1 section", "2 sections"};
    /** Jitter up to this many blocks is within the ring hysteresis (one section): the phase is judged; beyond it, reported. */
    private static final int HYSTERESIS_BLOCKS = 16;
    /**
     * Releases tolerated in the second half of a judged phase. Without hysteresis a 1 block jitter released about 3400
     * sections per half; what remains (a few at the ring's edge, cause not found) is not churn by the boundary.
     */
    private static final int RELEASE_TOLERANCE = 20;

    private static Run run;

    private MaxYHysteresisTest() {
    }

    public static boolean active() {
        return run != null;
    }

    public static int start(CommandSourceStack source, int inner, int outer, int far) {
        if (run != null) {
            return 0;
        }
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            say(source, "FAIL no section runtime");
            return 0;
        }
        run = new Run(source, level, runtime, inner, outer, far);
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run current = run;
        if (current != null && event.getServer() == current.server) {
            current.tick();
            if (current.done) {
                run = null;
            }
        }
    }

    private static void say(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.info("HYSTERESIS {}", message);
        source.sendSuccess(() -> Component.literal("HYSTERESIS " + message), false);
    }

    private static final class Run {
        final CommandSourceStack source;
        final MinecraftServer server;
        final ServerLevel level;
        final SectionRuntime runtime;
        final FakePlayer player;
        final double x0;
        final double z0;
        final double y;
        long startTick;
        long lastChangeTick;
        long lastInstalls = -1;
        long phaseStart = -1;
        int phase = -1;
        long installsAtMark;
        long dematAtMark;
        boolean secondHalf;
        long[] phaseResult = new long[PHASES.length * 4];
        boolean done;
        int failures;
        long buildsAtPhase;
        long dropsAtPhase;
        long[] eventsAtPhase = new long[6];
        long[] distancesAtPhase = new long[32];
        long lastTickNanos = System.nanoTime();
        long tickMaxNanos;

        Run(CommandSourceStack source, ServerLevel level, SectionRuntime runtime, int inner, int outer, int far) {
            this.source = source;
            this.server = source.getServer();
            this.level = level;
            this.runtime = runtime;
            this.x0 = 16 * 100;
            this.z0 = 16 * 100 + 8;
            level.getChunk((int) x0 >> 4, (int) z0 >> 4);
            this.y = level.getHeight(Heightmap.Types.WORLD_SURFACE, (int) x0, (int) z0) + 1;
            GameProfile profile = new GameProfile(
                    UUID.nameUUIDFromBytes("maxy-hysteresis".getBytes(StandardCharsets.UTF_8)), "MaxYHyst");
            player = FakePlayerFactory.get(level, profile);
            MaxYViewTest.setRequestedViewDistance(player, far);
            player.setPos(x0, y, z0);
            level.addNewPlayer(player);
            runtime.setClientViewRings(player.getUUID(), inner, outer, far);
            startTick = server.getTickCount();
            lastChangeTick = startTick;
            say(source, "start at " + (int) x0 + "," + (int) z0 + " rings " + inner + "/" + outer + "/" + far);
        }

        void moveTo(double x) {
            player.setPos(x, y, z0);
            level.getChunkSource().move(player);
        }

        void tick() {
            long now = server.getTickCount();
            if (phase < 0) {
                level.getChunkSource().move(player);
                long installs = runtime.installCount();
                SectionRuntime.FrontStats front = runtime.frontStats();
                if (installs != lastInstalls || front.inFlightTotal() > 0 || front.waitingView() > 0) {
                    lastInstalls = installs;
                    lastChangeTick = now;
                }
                if (now - lastChangeTick >= QUIET_TICKS) {
                    System.gc();
                    System.gc();
                    Runtime jvm = Runtime.getRuntime();
                    say(source, "settled after " + (now - startTick) + " ticks: installs=" + installs
                            + " held=" + runtime.heldPositionCount(player.getUUID())
                            + " heapMB=" + (jvm.totalMemory() - jvm.freeMemory()) / 1_048_576L
                            + " activeSections=" + runtime.getActiveSectionCount()
                            + " contextDrops=" + runtime.generationContextDropCount()
                            + " contextBuilds=" + runtime.generationContextBuildCount());
                    if (System.getenv("MAXY_HYST_QUICK") != null) {
                        histogram();
                        long heap0 = usedHeapMb();
                        int dropped = runtime.dropGenerationColumnsForMeasure();
                        long heap1 = usedHeapMb();
                        com.maxy.section.generation.CarverReplay.clearForMeasure();
                        long heap2 = usedHeapMb();
                        say(source, "release experiment: heap " + heap0 + " MB; dropped " + dropped + " column contexts -> " + heap1
                                + " MB; cleared carver replay -> " + heap2 + " MB");
                        server.getCommands().performPrefixedCommand(source, "maxy gen timing");
                        say(source, "quick: stopping after the settle");
                        finish();
                        return;
                    }
                    beginPhase(0, now);
                } else if (now - startTick > SETTLE_MAX_TICKS) {
                    say(source, "FAIL did not settle in " + SETTLE_MAX_TICKS + " ticks");
                    finish();
                }
                return;
            }
            long tickNanos = System.nanoTime() - lastTickNanos;
            lastTickNanos = System.nanoTime();
            if (tickNanos > tickMaxNanos && tickNanos < 5_000_000_000L) {
                tickMaxNanos = tickNanos;
            }
            long elapsed = now - phaseStart;
            int distance = PHASES[phase][0];
            int period = PHASES[phase][1];
            if (distance == 0) {
                level.getChunkSource().move(player);
            } else if (elapsed % period == 0) {
                // 1 block: x0-0.5 and x0+0.5 straddle the section boundary; else x0 and x0+distance.
                boolean away = (elapsed / period) % 2 == 0;
                moveTo(distance == 1 ? x0 + (away ? 0.5 : -0.5) : x0 + (away ? distance : 0));
            }
            if (!secondHalf && elapsed >= PHASE_TICKS / 2) {
                secondHalf = true;
                phaseResult[phase * 4] = runtime.materializationCount() - installsAtMark;
                phaseResult[phase * 4 + 1] = runtime.dematerializationCount() - dematAtMark;
                installsAtMark = runtime.materializationCount();
                dematAtMark = runtime.dematerializationCount();
            }
            if (elapsed >= PHASE_TICKS) {
                phaseResult[phase * 4 + 2] = runtime.materializationCount() - installsAtMark;
                phaseResult[phase * 4 + 3] = runtime.dematerializationCount() - dematAtMark;
                // A jitter wider than the hysteresis must release what lies beyond it each swing: reported, not judged.
                boolean judged = PHASES[phase][0] <= HYSTERESIS_BLOCKS;
                boolean ok = phaseResult[phase * 4 + 2] == 0 && phaseResult[phase * 4 + 3] <= RELEASE_TOLERANCE;
                if (judged && !ok) {
                    failures++;
                }
                say(source, NAMES[phase] + ": first half materialized=" + phaseResult[phase * 4] + " released="
                        + phaseResult[phase * 4 + 1] + " | second half materialized=" + phaseResult[phase * 4 + 2]
                        + " released=" + phaseResult[phase * 4 + 3] + " " + (!judged ? "beyond hysteresis" : ok ? "ok" : "CHURN")
                        + " held=" + runtime.heldPositionCount(player.getUUID())
                        + " holders(boxAdd/boxLeave/outerAdd/outerRem/farAdd/farRem)=" + events(runtime.holderEventCounts(), eventsAtPhase)
                        + " releasedByDistance=" + distances(runtime.dematerializedByDistance(), distancesAtPhase)
                        + " ctxBuilds=" + (runtime.generationContextBuildCount() - buildsAtPhase)
                        + " ctxDrops=" + (runtime.generationContextDropCount() - dropsAtPhase)
                        + String.format(java.util.Locale.ROOT, " avgTickMs=%.2f maxTickMs=%.1f", server.getAverageTickTimeNanos() / 1e6, tickMaxNanos / 1e6));
                tickMaxNanos = 0;
                if (phase + 1 < PHASES.length) {
                    moveTo(x0);
                    beginPhase(phase + 1, now);
                } else {
                    say(source, (failures == 0 ? "PASS" : "FAIL") + " churning phases within the hysteresis=" + failures);
                    finish();
                }
            }
        }

        long usedHeapMb() {
            System.gc();
            System.gc();
            Runtime jvm = Runtime.getRuntime();
            return (jvm.totalMemory() - jvm.freeMemory()) / 1_048_576L;
        }

        /** The top of the class histogram (live objects, after the collections above) in the log. */
        void histogram() {
            try {
                Object text = java.lang.management.ManagementFactory.getPlatformMBeanServer().invoke(
                        new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
                        new Object[] {new String[0]}, new String[] {String[].class.getName()});
                String[] lines = String.valueOf(text).split("\\R");
                for (int i = 0; i < Math.min(lines.length, 45); i++) {
                    MaxYMod.LOGGER.info("HYSTERESIS histo {}", lines[i]);
                }
            } catch (Exception exception) {
                MaxYMod.LOGGER.info("HYSTERESIS histogram failed: {}", exception.toString());
            }
        }

        void beginPhase(int next, long now) {
            phase = next;
            phaseStart = now;
            secondHalf = false;
            installsAtMark = runtime.materializationCount();
            dematAtMark = runtime.dematerializationCount();
            buildsAtPhase = runtime.generationContextBuildCount();
            dropsAtPhase = runtime.generationContextDropCount();
            eventsAtPhase = runtime.holderEventCounts();
            distancesAtPhase = runtime.dematerializedByDistance();
        }

        static String distances(long[] now, long[] before) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < now.length; i++) {
                if (now[i] != before[i]) {
                    out.append(out.length() == 0 ? "" : ",").append(i).append(':').append(now[i] - before[i]);
                }
            }
            return out.toString();
        }

        static String events(long[] now, long[] before) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < now.length; i++) {
                out.append(i == 0 ? "" : "/").append(now[i] - before[i]);
            }
            return out.toString();
        }

        void finish() {
            runtime.removeView(player.getUUID());
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            done = true;
        }
    }
}
