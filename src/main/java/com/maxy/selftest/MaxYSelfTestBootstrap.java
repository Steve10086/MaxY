package com.maxy.selftest;

import java.util.List;

import com.maxy.MaxYMod;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev-only bootstrap for all MaxY self-test tick hooks and {@code /maxy} test subcommands.
 * Excluded from release jars via {@code build.gradle}; production code never holds a hard reference to this class.
 */
@EventBusSubscriber(modid = MaxYMod.MODID)
public final class MaxYSelfTestBootstrap {
    private MaxYSelfTestBootstrap() {
    }

    @SubscribeEvent
    public static void onServerTickPre(ServerTickEvent.Pre event) {
        MaxYEntityLoadTest.onServerTickPre(event);
        com.maxy.selftest.bench.MaxYBenchSuite.onServerTickPre(event);
    }

    @SubscribeEvent
    public static void onServerTickPost(ServerTickEvent.Post event) {
        MaxYSelfTest.onServerTick(event);
        MaxYCarverTest.onServerTick(event);
        MaxYViewTest.onServerTick(event);
        MaxYRingOrder.onServerTick(event);
        MaxYEntityLoadTest.onServerTickPost(event);
        com.maxy.selftest.bench.MaxYBenchSuite.onServerTickPost(event);
    }

    public static void registerCommands(LiteralArgumentBuilder<CommandSourceStack> root) {
        root
                .then(Commands.literal("selftest").executes(MaxYSelfTestBootstrap::selftest))
                .then(Commands.literal("loadtest")
                        .executes(MaxYSelfTestBootstrap::loadtest)
                        .then(Commands.argument("count", IntegerArgumentType.integer())
                                .executes(MaxYSelfTestBootstrap::loadtestWithCount)))
                .then(Commands.literal("benchmark").executes(MaxYSelfTestBootstrap::benchmark))
                .then(Commands.literal("bench")
                        .then(Commands.literal("profile")
                                .then(Commands.literal("start")
                                        .then(Commands.argument("label", StringArgumentType.word())
                                                .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.profileStart(
                                                        context.getSource(), StringArgumentType.getString(context, "label")))))
                                .then(Commands.literal("stop")
                                        .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.profileStop(context.getSource()))))
                        .then(Commands.literal("static")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                                .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                                        .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                                .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.startStaticSpawn(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(context, "label"),
                                                                        IntegerArgumentType.getInteger(context, "inner"),
                                                                        IntegerArgumentType.getInteger(context, "outer"),
                                                                        IntegerArgumentType.getInteger(context, "far"))))))))
                        .then(Commands.literal("tp")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                                                        .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                                                                .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                                                        .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.startTeleport(
                                                                                                context.getSource(),
                                                                                                StringArgumentType.getString(context, "label"),
                                                                                                IntegerArgumentType.getInteger(context, "x"),
                                                                                                IntegerArgumentType.getInteger(context, "y"),
                                                                                                IntegerArgumentType.getInteger(context, "z"),
                                                                                                IntegerArgumentType.getInteger(context, "inner"),
                                                                                                IntegerArgumentType.getInteger(context, "outer"),
                                                                                                IntegerArgumentType.getInteger(context, "far")))))))))))
                        .then(Commands.literal("move")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .then(Commands.argument("axis", StringArgumentType.word())
                                                                        .then(Commands.argument("speeds", StringArgumentType.string())
                                                                                .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 300))
                                                                                        .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                                                                                .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                                                                                        .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                                                                                .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.startMove(
                                                                                                                        context.getSource(),
                                                                                                                        StringArgumentType.getString(context, "label"),
                                                                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                                                                        StringArgumentType.getString(context, "axis"),
                                                                                                                        StringArgumentType.getString(context, "speeds"),
                                                                                                                        IntegerArgumentType.getInteger(context, "seconds"),
                                                                                                                        IntegerArgumentType.getInteger(context, "inner"),
                                                                                                                        IntegerArgumentType.getInteger(context, "outer"),
                                                                                                                        IntegerArgumentType.getInteger(context, "far"))))))))))))))
                        .then(Commands.literal("dh")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                                        .then(Commands.argument("grid", IntegerArgumentType.integer(1, 16))
                                                                .then(Commands.argument("stepChunks", IntegerArgumentType.integer(1, 32))
                                                                        .executes(context -> com.maxy.selftest.bench.MaxYBenchSuite.runDhVerify(
                                                                                context.getSource(),
                                                                                StringArgumentType.getString(context, "label"),
                                                                                IntegerArgumentType.getInteger(context, "chunkX"),
                                                                                IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                                IntegerArgumentType.getInteger(context, "grid"),
                                                                                IntegerArgumentType.getInteger(context, "stepChunks")))))))))
                        .then(Commands.literal("dhsuite")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .executes(context -> com.maxy.selftest.bench.MaxYDhBenchSuite.runSuite(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "label"),
                                                "all"))
                                        .then(Commands.argument("selector", StringArgumentType.word())
                                                .executes(context -> com.maxy.selftest.bench.MaxYDhBenchSuite.runSuite(
                                                        context.getSource(),
                                                        StringArgumentType.getString(context, "label"),
                                                        StringArgumentType.getString(context, "selector"))))))
                        .then(Commands.literal("dhreal")
                                .then(Commands.argument("label", StringArgumentType.word())
                                        .executes(context -> com.maxy.selftest.bench.MaxYDhRealBench.runSuite(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "label"),
                                                "all"))
                                        .then(Commands.argument("selector", StringArgumentType.word())
                                                .executes(context -> com.maxy.selftest.bench.MaxYDhRealBench.runSuite(
                                                        context.getSource(),
                                                        StringArgumentType.getString(context, "label"),
                                                        StringArgumentType.getString(context, "selector")))))))
                .then(Commands.literal("fakeview")
                        .then(Commands.literal("hold")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                        .executes(context -> MaxYViewTest.hold(
                                                                context.getSource(),
                                                                IntegerArgumentType.getInteger(context, "x"),
                                                                IntegerArgumentType.getInteger(context, "z"),
                                                                IntegerArgumentType.getInteger(context, "viewDistance")))))))
                        .then(Commands.literal("release")
                                .executes(context -> MaxYViewTest.releaseHeld(context.getSource()))))
                .then(Commands.literal("viewtest")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                .executes(context -> MaxYViewTest.start(
                                                        context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "x"),
                                                        IntegerArgumentType.getInteger(context, "z"),
                                                        IntegerArgumentType.getInteger(context, "viewDistance"),
                                                        1, 0))
                                                .then(Commands.argument("players", IntegerArgumentType.integer(1, 8))
                                                        .then(Commands.argument("spacingBlocks", IntegerArgumentType.integer(0, 100000))
                                                                .executes(context -> MaxYViewTest.start(
                                                                        context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "viewDistance"),
                                                                        IntegerArgumentType.getInteger(context, "players"),
                                                                        IntegerArgumentType.getInteger(context, "spacingBlocks")))))))))
                .then(Commands.literal("viewwalk")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                .then(Commands.argument("blocksPerSecond", IntegerArgumentType.integer(1, 200))
                                                        .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 600))
                                                                .executes(context -> MaxYViewTest.walk(
                                                                        context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "viewDistance"),
                                                                        IntegerArgumentType.getInteger(context, "blocksPerSecond"),
                                                                        IntegerArgumentType.getInteger(context, "seconds"), false))))))))
                .then(Commands.literal("vanillawalk")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                .then(Commands.argument("blocksPerSecond", IntegerArgumentType.integer(1, 200))
                                                        .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 600))
                                                                .executes(context -> MaxYViewTest.walk(
                                                                        context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "viewDistance"),
                                                                        IntegerArgumentType.getInteger(context, "blocksPerSecond"),
                                                                        IntegerArgumentType.getInteger(context, "seconds"), true))))))))
                .then(Commands.literal("viewrings")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                                .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                                        .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                                .executes(context -> MaxYViewTest.startWithRings(
                                                                        context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "inner"),
                                                                        IntegerArgumentType.getInteger(context, "outer"),
                                                                        IntegerArgumentType.getInteger(context, "far")))))))))
                .then(Commands.literal("ringorder")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("boxRadius", IntegerArgumentType.integer(1, 8))
                                                        .then(Commands.argument("stages", StringArgumentType.greedyString())
                                                                .executes(context -> MaxYRingOrder.start(context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "boxRadius"),
                                                                        StringArgumentType.getString(context, "stages")))))))))
                .then(Commands.literal("carvertest")
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .then(Commands.argument("sectionY", IntegerArgumentType.integer())
                                                .executes(context -> MaxYCarverTest.start(
                                                        context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                        IntegerArgumentType.getInteger(context, "sectionY")))))))
                .then(Commands.literal("persisttest")
                        .executes(MaxYSelfTestBootstrap::persistUsage)
                        .then(Commands.literal("setup").executes(context -> MaxYPersistTest.setup(context.getSource())))
                        .then(Commands.literal("check").executes(context -> MaxYPersistTest.check(context.getSource())))
                        .then(Commands.literal("clear").executes(context -> MaxYPersistTest.clear(context.getSource()))))
                .then(Commands.literal("gendigest")
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 8))
                                                .then(Commands.argument("minSection", IntegerArgumentType.integer())
                                                        .then(Commands.argument("maxSection", IntegerArgumentType.integer())
                                                                .then(Commands.argument("order", StringArgumentType.word())
                                                                        .executes(context -> MaxYGenDigest.run(context.getSource(),
                                                                                IntegerArgumentType.getInteger(context, "chunkX"),
                                                                                IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                                IntegerArgumentType.getInteger(context, "radius"),
                                                                                IntegerArgumentType.getInteger(context, "minSection"),
                                                                                IntegerArgumentType.getInteger(context, "maxSection"),
                                                                                StringArgumentType.getString(context, "order"), 1L))
                                                                        .then(Commands.argument("seed", LongArgumentType.longArg())
                                                                                .executes(context -> MaxYGenDigest.run(context.getSource(),
                                                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                                        IntegerArgumentType.getInteger(context, "radius"),
                                                                                        IntegerArgumentType.getInteger(context, "minSection"),
                                                                                        IntegerArgumentType.getInteger(context, "maxSection"),
                                                                                        StringArgumentType.getString(context, "order"),
                                                                                        LongArgumentType.getLong(context, "seed")))))))))))
                .then(Commands.literal("farpersist")
                        .then(Commands.literal("setup").executes(context -> MaxYFarPersistTest.setup(context.getSource())))
                        .then(Commands.literal("check").executes(context -> MaxYFarPersistTest.check(context.getSource()))))
                .then(Commands.literal("extremey").executes(context -> MaxYExtremeYTest.start(context.getSource(), 0, 0, "all"))
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .executes(context -> MaxYExtremeYTest.start(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "chunkX"),
                                                IntegerArgumentType.getInteger(context, "chunkZ"), "all"))
                                        .then(Commands.argument("mode", StringArgumentType.word())
                                                .executes(context -> MaxYExtremeYTest.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                        StringArgumentType.getString(context, "mode")))))))
                .then(Commands.literal("heightprobe")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .executes(context -> MaxYHeightProbe.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "x"),
                                                        IntegerArgumentType.getInteger(context, "z"),
                                                        IntegerArgumentType.getInteger(context, "y")))))))
                .then(Commands.literal("hysteresis")
                        .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                        .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                .executes(context -> MaxYHysteresisTest.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "inner"),
                                                        IntegerArgumentType.getInteger(context, "outer"),
                                                        IntegerArgumentType.getInteger(context, "far")))))))
                .then(Commands.literal("compat")
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .then(Commands.argument("grid", IntegerArgumentType.integer(1, 16))
                                                .then(Commands.argument("spacing", IntegerArgumentType.integer(1, 1000))
                                                        .executes(context -> {
                                                            List<String> lines = com.maxy.gametest.CompatProbe.run(
                                                                    context.getSource().getLevel(),
                                                                    IntegerArgumentType.getInteger(context, "chunkX"),
                                                                    IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                    IntegerArgumentType.getInteger(context, "grid"),
                                                                    IntegerArgumentType.getInteger(context, "spacing"));
                                                            MaxYMod.LOGGER.info("MaxY compat: {}", String.join(" | ", lines));
                                                            for (String line : lines) {
                                                                context.getSource().sendSuccess(() -> Component.literal(line), false);
                                                            }
                                                            return 1;
                                                        }))))));
    }

    private static int selftest(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        int result = MaxYSelfTest.start(source);
        if (result > 0) {
            source.sendSuccess(() -> Component.literal("MaxY selftest started; watch chat."), false);
        }
        return result;
    }

    private static int loadtest(CommandContext<CommandSourceStack> context) {
        return MaxYEntityLoadTest.start(context.getSource(), MaxYEntityLoadTest.DEFAULT_COUNT);
    }

    private static int loadtestWithCount(CommandContext<CommandSourceStack> context) {
        return MaxYEntityLoadTest.start(
                context.getSource(),
                IntegerArgumentType.getInteger(context, "count"));
    }

    private static int benchmark(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        String summary = MaxYSelfTest.benchmarkSummary(source.getLevel());
        MaxYMod.LOGGER.info("MaxY benchmark: {}", summary);
        source.sendSuccess(() -> Component.literal("MaxY benchmark: " + summary), false);
        return 1;
    }

    private static int persistUsage(CommandContext<CommandSourceStack> context) {
        context.getSource().sendFailure(Component.literal(
                "MaxY: usage: /maxy persisttest setup|check|clear"));
        return 0;
    }
}
