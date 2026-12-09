package com.maxy.command;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.selftest.MaxYEntityLoadTest;
import com.maxy.selftest.MaxYPersistTest;
import com.maxy.selftest.MaxYSelfTest;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

public final class MaxYCommands {
    private static final int MAX_DUMP_ENTRIES = 100;
    private static final int MAX_VERIFY_ENTRIES = 100;
    private static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));

    private MaxYCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("maxy")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("sections")
                        .then(Commands.literal("status").executes(MaxYCommands::status))
                        .then(Commands.literal("dump").executes(MaxYCommands::dump))
                        .then(Commands.literal("verify").executes(MaxYCommands::verify))
                        .then(Commands.literal("force")
                                .executes(MaxYCommands::forcePlayerSection)
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                                        .executes(MaxYCommands::forceSection)))))
                        .then(Commands.literal("unforce")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                                        .executes(MaxYCommands::unforceSection)))))
                        .then(Commands.literal("rebuild")
                                .executes(MaxYCommands::rebuildPlayerSection)
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                                        .executes(MaxYCommands::rebuildSection))))))
                .then(Commands.literal("gen")
                        .then(Commands.literal("dump").executes(MaxYCommands::generationDump))
                        .then(Commands.literal("bench")
                                .then(Commands.argument("radius", IntegerArgumentType.integer(1, 32))
                                        .then(Commands.argument("offsetChunks", IntegerArgumentType.integer())
                                                .executes(MaxYCommands::generationBench))))
                        .then(Commands.literal("sbench")
                                .then(Commands.argument("mode", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 8))
                                                .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                                        .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                                                .executes(MaxYCommands::sectionBench))))))
                        .then(Commands.literal("report").executes(context -> {
                            int dump = generationDump(context);
                            return generationTiming(context) + dump;
                        }))
                        .then(Commands.literal("timing")
                                .executes(MaxYCommands::generationTiming)
                                .then(Commands.literal("reset").executes(context -> {
                                    com.maxy.section.generation.GenerationTimings.reset();
                                    com.maxy.section.generation.ChunkStatusTimeline.reset();
                                    context.getSource().sendSuccess(
                                            () -> Component.literal("MaxY: generation timing reset."), false);
                                    return 1;
                                }))))
                .then(Commands.literal("lightscan")
                        .executes(context -> LightScanCommand.execute(context.getSource(), -1))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(0))
                                .executes(context -> LightScanCommand.execute(
                                        context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("selftest").executes(MaxYCommands::selftest))
                .then(Commands.literal("loadtest")
                        .executes(MaxYCommands::loadtest)
                        .then(Commands.argument("count", IntegerArgumentType.integer())
                                .executes(MaxYCommands::loadtestWithCount)))
                .then(Commands.literal("benchmark").executes(MaxYCommands::benchmark))
                .then(Commands.literal("save").executes(MaxYCommands::save))
                .then(Commands.literal("fakeview")
                        .then(Commands.literal("hold")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                        .executes(context -> com.maxy.selftest.MaxYViewTest.hold(
                                                                context.getSource(),
                                                                IntegerArgumentType.getInteger(context, "x"),
                                                                IntegerArgumentType.getInteger(context, "z"),
                                                                IntegerArgumentType.getInteger(context, "viewDistance")))))))
                        .then(Commands.literal("release")
                                .executes(context -> com.maxy.selftest.MaxYViewTest.releaseHeld(context.getSource()))))
                .then(Commands.literal("viewtest")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("viewDistance", IntegerArgumentType.integer(2, 32))
                                                .executes(context -> com.maxy.selftest.MaxYViewTest.start(
                                                        context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "x"),
                                                        IntegerArgumentType.getInteger(context, "z"),
                                                        IntegerArgumentType.getInteger(context, "viewDistance"),
                                                        1, 0))
                                                .then(Commands.argument("players", IntegerArgumentType.integer(1, 8))
                                                        .then(Commands.argument("spacingBlocks", IntegerArgumentType.integer(0, 100000))
                                                                .executes(context -> com.maxy.selftest.MaxYViewTest.start(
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
                                                                .executes(context -> com.maxy.selftest.MaxYViewTest.walk(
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
                                                                .executes(context -> com.maxy.selftest.MaxYViewTest.walk(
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
                                                                .executes(context -> com.maxy.selftest.MaxYViewTest.startWithRings(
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
                                                        .then(Commands.argument("stages", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                                                .executes(context -> com.maxy.selftest.MaxYRingOrder.start(context.getSource(),
                                                                        IntegerArgumentType.getInteger(context, "x"),
                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                        IntegerArgumentType.getInteger(context, "z"),
                                                                        IntegerArgumentType.getInteger(context, "boxRadius"),
                                                                        com.mojang.brigadier.arguments.StringArgumentType.getString(context, "stages")))))))))
                .then(Commands.literal("carvertest")
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .then(Commands.argument("sectionY", IntegerArgumentType.integer())
                                                .executes(context -> com.maxy.selftest.MaxYCarverTest.start(
                                                        context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                        IntegerArgumentType.getInteger(context, "sectionY")))))))
                .then(Commands.literal("persisttest")
                        .executes(MaxYCommands::persistUsage)
                        .then(Commands.literal("setup").executes(MaxYCommands::persistSetup))
                        .then(Commands.literal("check").executes(MaxYCommands::persistCheck))
                        .then(Commands.literal("clear").executes(MaxYCommands::persistClear)))
                .then(Commands.literal("gendigest")
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 8))
                                                .then(Commands.argument("minSection", IntegerArgumentType.integer())
                                                        .then(Commands.argument("maxSection", IntegerArgumentType.integer())
                                                                .then(Commands.argument("order", com.mojang.brigadier.arguments.StringArgumentType.word())
                                                                        .executes(context -> com.maxy.selftest.MaxYGenDigest.run(context.getSource(),
                                                                                IntegerArgumentType.getInteger(context, "chunkX"),
                                                                                IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                                IntegerArgumentType.getInteger(context, "radius"),
                                                                                IntegerArgumentType.getInteger(context, "minSection"),
                                                                                IntegerArgumentType.getInteger(context, "maxSection"),
                                                                                com.mojang.brigadier.arguments.StringArgumentType.getString(context, "order"), 1L))
                                                                        .then(Commands.argument("seed", com.mojang.brigadier.arguments.LongArgumentType.longArg())
                                                                                .executes(context -> com.maxy.selftest.MaxYGenDigest.run(context.getSource(),
                                                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                                                        IntegerArgumentType.getInteger(context, "radius"),
                                                                                        IntegerArgumentType.getInteger(context, "minSection"),
                                                                                        IntegerArgumentType.getInteger(context, "maxSection"),
                                                                                        com.mojang.brigadier.arguments.StringArgumentType.getString(context, "order"),
                                                                                        com.mojang.brigadier.arguments.LongArgumentType.getLong(context, "seed")))))))))))
                .then(Commands.literal("farpersist")
                        .then(Commands.literal("setup").executes(context -> com.maxy.selftest.MaxYFarPersistTest.setup(context.getSource())))
                        .then(Commands.literal("check").executes(context -> com.maxy.selftest.MaxYFarPersistTest.check(context.getSource()))))
                .then(Commands.literal("extremey").executes(context -> com.maxy.selftest.MaxYExtremeYTest.start(context.getSource(), 0, 0, "all"))
                        .then(Commands.argument("chunkX", IntegerArgumentType.integer())
                                .then(Commands.argument("chunkZ", IntegerArgumentType.integer())
                                        .executes(context -> com.maxy.selftest.MaxYExtremeYTest.start(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "chunkX"),
                                                IntegerArgumentType.getInteger(context, "chunkZ"), "all"))
                                        .then(Commands.argument("mode", com.mojang.brigadier.arguments.StringArgumentType.word())
                                                .executes(context -> com.maxy.selftest.MaxYExtremeYTest.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "chunkX"),
                                                        IntegerArgumentType.getInteger(context, "chunkZ"),
                                                        com.mojang.brigadier.arguments.StringArgumentType.getString(context, "mode")))))))
                .then(Commands.literal("heightprobe")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                                .executes(context -> com.maxy.selftest.MaxYHeightProbe.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "x"),
                                                        IntegerArgumentType.getInteger(context, "z"),
                                                        IntegerArgumentType.getInteger(context, "y")))))))
                .then(Commands.literal("hysteresis")
                        .then(Commands.argument("inner", IntegerArgumentType.integer(2, 32))
                                .then(Commands.argument("outer", IntegerArgumentType.integer(2, 32))
                                        .then(Commands.argument("far", IntegerArgumentType.integer(2, 32))
                                                .executes(context -> com.maxy.selftest.MaxYHysteresisTest.start(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "inner"),
                                                        IntegerArgumentType.getInteger(context, "outer"),
                                                        IntegerArgumentType.getInteger(context, "far")))))))
                .then(Commands.literal("dim").executes(MaxYCommands::dim))
                .then(Commands.literal("count")
                        .then(Commands.argument("block", net.minecraft.commands.arguments.ResourceLocationArgument.id())
                                .then(Commands.argument("from", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                        .then(Commands.argument("to", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                                .executes(MaxYCommands::countBlocks)))))
                .then(Commands.literal("dungeons")
                        .then(Commands.argument("from", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                .then(Commands.argument("to", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                        .executes(MaxYCommands::dungeons))))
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
                                                        }))))))
                .then(Commands.literal("probe")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .executes(context -> {
                                                    ServerLevel level = context.getSource().getLevel();
                                                    SectionRuntime runtime = SectionRuntime.get(level);
                                                    long pos = SectionPos.asLong(new net.minecraft.core.BlockPos(
                                                            IntegerArgumentType.getInteger(context, "x"),
                                                            IntegerArgumentType.getInteger(context, "y"),
                                                            IntegerArgumentType.getInteger(context, "z")));
                                                    String text = "loaded=" + runtime.isSectionLoaded(pos)
                                                            + " awaiting=" + runtime.isAwaitingGeneration(pos)
                                                            + " access=" + runtime.ensureSectionAccess(pos, com.maxy.section.FullSectionStatus.FULL).status()
                                                            + " loadedAfter=" + runtime.isSectionLoaded(pos);
                                                    context.getSource().sendSuccess(() -> Component.literal(text), false);
                                                    return 1;
                                                })))))
                .then(Commands.literal("biomes")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .executes(MaxYCommands::biomes)))))
                .then(Commands.literal("light")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .executes(MaxYCommands::light)))))
                .then(Commands.literal("abyss").executes(MaxYCommands::abyss)
                        .then(Commands.literal("info")
                                .then(Commands.argument("x", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                .executes(context -> {
                                                    int x = IntegerArgumentType.getInteger(context, "x");
                                                    int z = IntegerArgumentType.getInteger(context, "z");
                                                    com.maxy.world.Abyss.Center center = com.maxy.world.Abyss.get().nearest(x, z);
                                                    String text = "MaxY: nearest abyss center " + center.x() + ", " + center.z()
                                                            + ", " + (int) Math.round(center.distance(x, z)) + " blocks from " + x + ", " + z;
                                                    context.getSource().sendSuccess(() -> Component.literal(text), false);
                                                    return 1;
                                                })))))
                .then(Commands.literal("tickets").executes(context -> tickets(context)))
                .then(Commands.literal("metastatus").executes(context -> {
                    SectionRuntime runtime = SectionRuntime.get(context.getSource().getLevel());
                    String text = runtime == null ? "no runtime" : runtime.metadataStatus();
                    context.getSource().sendSuccess(() -> Component.literal(text), false);
                    return 1;
                }))
                .then(Commands.literal("metacheck")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 16))
                                                .executes(context -> metacheck(context))))))
                .then(Commands.literal("slots")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 32))
                                                .executes(context -> slots(context))))))
                .then(Commands.literal("column")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(context -> column(context, Integer.MIN_VALUE, Integer.MAX_VALUE))
                                        .then(Commands.argument("minY", IntegerArgumentType.integer())
                                                .then(Commands.argument("maxY", IntegerArgumentType.integer())
                                                        .executes(context -> column(context,
                                                                IntegerArgumentType.getInteger(context, "minY"),
                                                                IntegerArgumentType.getInteger(context, "maxY")))))))));
    }

    /** Dev: how many vanilla tickets the server holds, by type (purgeStaleTickets walks all of them each tick). */
    private static int tickets(CommandContext<CommandSourceStack> context) {
        ServerLevel level = context.getSource().getLevel();
        net.minecraft.server.level.DistanceManager distance =
                ((com.maxy.mixin.ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        java.util.Map<String, Integer> byType = new java.util.TreeMap<>();
        int positions = 0;
        int total = 0;
        for (net.minecraft.util.SortedArraySet<net.minecraft.server.level.Ticket<?>> set
                : ((com.maxy.mixin.DistanceManagerTicketsAccessor) distance).maxy$tickets().values()) {
            positions++;
            for (net.minecraft.server.level.Ticket<?> ticket : set) {
                total++;
                byType.merge(String.valueOf(ticket.getType()), 1, Integer::sum);
            }
        }
        String text = "Tickets: positions=" + positions + " total=" + total + " " + byType;
        com.maxy.MaxYMod.LOGGER.info(text);
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    /**
     * Dev: column metadata from the level's structure manager (vanilla path) against the index-backed
     * manager (the unified background path), for an n x n block of columns. Blocking is fine here.
     */
    private static int metacheck(CommandContext<CommandSourceStack> context) {
        ServerLevel level = context.getSource().getLevel();
        int cx = IntegerArgumentType.getInteger(context, "x") >> 4;
        int cz = IntegerArgumentType.getInteger(context, "z") >> 4;
        int n = IntegerArgumentType.getInteger(context, "n");
        net.minecraft.world.level.chunk.ChunkGenerator generator = level.getChunkSource().getGenerator();
        net.minecraft.world.level.levelgen.RandomState randomState = level.getChunkSource().randomState();
        int columns = 0;
        int mismatched = 0;
        int withStarts = 0;
        int emptyDiffers = 0;
        StringBuilder first = new StringBuilder();
        for (int dx = 0; dx < n; dx++) {
            for (int dz = 0; dz < n; dz++) {
                net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(cx + dx, cz + dz);
                // Make the structure neighbourhood loaded (dev only), then read it as chunk data.
                for (int ax = -8; ax <= 8; ax++) {
                    for (int az = -8; az <= 8; az++) {
                        level.getChunk(pos.x + ax, pos.z + az, net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_REFERENCES, true);
                    }
                }
                com.maxy.section.generation.VanillaSectionStructureIndex index =
                        com.maxy.section.generation.VanillaSectionStructureIndex.fromColumn(pos, target -> {
                            net.minecraft.world.level.chunk.ChunkAccess chunk = level.getChunk(
                                    target.x, target.z, net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_REFERENCES, true);
                            return com.maxy.section.generation.VanillaSectionStructureIndex.ColumnStructureData.from(chunk);
                        });
                com.maxy.section.generation.ColumnMetadata vanilla =
                        com.maxy.section.generation.ColumnMetadata.generate(level, pos);
                com.maxy.section.generation.ColumnMetadata indexed =
                        com.maxy.section.generation.ColumnMetadata.generate(level, pos, generator, randomState,
                                com.maxy.section.generation.IndexStructureManager.create(level, index));
                columns++;
                // Sanity: a manager with no starts must differ from the vanilla result where structures shape the terrain.
                com.maxy.section.generation.ColumnMetadata empty =
                        com.maxy.section.generation.ColumnMetadata.generate(level, pos, generator, randomState,
                                com.maxy.section.generation.IndexStructureManager.create(level, null));
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        for (net.minecraft.world.level.levelgen.Heightmap.Types type
                                : net.minecraft.world.level.levelgen.Heightmap.Types.values()) {
                            if (vanilla.height(type, x, z) != empty.height(type, x, z)) {
                                emptyDiffers++;
                                x = 99;
                                z = 99;
                                break;
                            }
                        }
                    }
                }
                if (index.startCount() > 0) {
                    withStarts++;
                }
                boolean same = true;
                for (int z = 0; z < 16 && same; z++) {
                    for (int x = 0; x < 16 && same; x++) {
                        for (net.minecraft.world.level.levelgen.Heightmap.Types type
                                : net.minecraft.world.level.levelgen.Heightmap.Types.values()) {
                            if (vanilla.height(type, x, z) != indexed.height(type, x, z)) {
                                same = false;
                                break;
                            }
                        }
                    }
                }
                if (!same) {
                    mismatched++;
                    if (first.length() == 0) {
                        first.append(" first at ").append(pos.x).append(' ').append(pos.z);
                    }
                }
            }
        }
        String text = "Metacheck " + n + "x" + n + " at " + cx + " " + cz + ": columns=" + columns
                + " withStarts=" + withStarts + " mismatched=" + mismatched + " noStartsDiffers=" + emptyDiffers + first;
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    /**
     * Dev: loads an n x n block of columns (no reads) and reports how many section slots they hold.
     * Under the lazy column window the count is what loading alone allocated.
     */
    private static int slots(CommandContext<CommandSourceStack> context) {
        ServerLevel level = context.getSource().getLevel();
        int x = IntegerArgumentType.getInteger(context, "x") >> 4;
        int z = IntegerArgumentType.getInteger(context, "z") >> 4;
        int n = IntegerArgumentType.getInteger(context, "n");
        long[] held = {0};
        long total = 0;
        for (int dx = 0; dx < n; dx++) {
            for (int dz = 0; dz < n; dz++) {
                if (level.getChunk(x + dx, z + dz) instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
                    total += chunk.getSectionsCount();
                    com.maxy.section.ColumnSections.forEach(chunk, (sectionY, section) -> held[0]++);
                }
            }
        }
        String text = "Sections held " + n + "x" + n + " at " + x + " " + z + ": " + held[0] + "/" + total
                + (com.maxy.section.ColumnSections.ENABLED ? " (sparse)" : " (full)");
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    /**
     * Dev: the 64 quart biomes stored in the section holding (x, y, z) against what the biome source
     * gives for them now; lists every quart that differs. The section is generated or loaded first.
     */
    private static int biomes(CommandContext<CommandSourceStack> context) {
        ServerLevel level = context.getSource().getLevel();
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"), IntegerArgumentType.getInteger(context, "z"));
        SectionPos section = SectionPos.of(pos);
        SectionRuntime.generatingReads(pos.getY(), pos.getY(), () -> level.getBlockState(pos));
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunk(section.x(), section.z());
        net.minecraft.world.level.chunk.LevelChunkSection stored = com.maxy.section.ColumnSections.peek(chunk, section.y());
        net.minecraft.world.level.levelgen.RandomState random = level.getChunkSource().randomState();
        net.minecraft.world.level.biome.BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        List<String> lines = new ArrayList<>();
        int differing = 0;
        for (int qy = 0; qy < 4; qy++) {
            for (int qz = 0; qz < 4; qz++) {
                for (int qx = 0; qx < 4; qx++) {
                    int quartX = section.x() * 4 + qx;
                    int quartY = section.y() * 4 + qy;
                    int quartZ = section.z() * 4 + qz;
                    String have = stored.getNoiseBiome(qx, qy, qz).unwrapKey().map(key -> key.location().getPath()).orElse("?");
                    String want = source.getNoiseBiome(quartX, quartY, quartZ, random.sampler())
                            .unwrapKey().map(key -> key.location().getPath()).orElse("?");
                    if (!have.equals(want)) {
                        differing++;
                        int bx = net.minecraft.core.QuartPos.toBlock(quartX) + 2;
                        int bz = net.minecraft.core.QuartPos.toBlock(quartZ) + 2;
                        lines.add("  quart " + qx + "," + qy + "," + qz + " (block " + bx + "," + net.minecraft.core.QuartPos.toBlock(quartY)
                                + "," + bz + ", r=" + (int) com.maxy.world.AbyssDensity.distance(bx, bz) + "): stored " + have + ", source " + want);
                    }
                }
            }
        }
        String head = "Biomes of section " + section.x() + "," + section.y() + "," + section.z() + ": "
                + differing + " of 64 quarts differ from the biome source"
                + " (stored at quart 0,0,0: " + stored.getNoiseBiome(0, 0, 0).unwrapKey().map(key -> key.location().getPath()).orElse("?") + ")";
        context.getSource().sendSuccess(() -> Component.literal(head), false);
        for (String line : lines) {
            context.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        MaxYMod.LOGGER.info("{}\n{}", head, String.join("\n", lines));
        return 1;
    }

    /** Dev: the server's sky light at a block and its column's MaxY sky sources. */
    private static int light(CommandContext<CommandSourceStack> context) {
        ServerLevel level = context.getSource().getLevel();
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"), IntegerArgumentType.getInteger(context, "z"));
        net.minecraft.world.level.chunk.DataLayer layer = level.getLightEngine().getLayerListener(net.minecraft.world.level.LightLayer.SKY)
                .getDataLayerData(SectionPos.of(pos));
        StringBuilder text = new StringBuilder("Light " + pos.toShortString() + ": nibble="
                + (layer == null ? "none" : layer.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15))
                + " brightness=" + level.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos)
                + " lightWork=" + level.getLightEngine().hasLightWork());
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk != null && ((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSkyLightSources()
                instanceof com.maxy.section.SectionSkyLightSources sources) {
            text.append(" source=").append(sources.getLowestSourceY(pos.getX(), pos.getZ()))
                    .append(" raw=").append(sources.getRawLowestSourceY(pos.getX(), pos.getZ()))
                    .append(" darkTop=").append(sources.getDarkTop())
                    .append(" openSky=").append(sources.isOpenSky(pos.getX(), pos.getZ()));
        }
        String result = text.toString();
        context.getSource().sendSuccess(() -> Component.literal(result), false);
        return 1;
    }

    /**
     * {@code /maxy abyss}: in World 2, teleports the player onto the mountain ring of the nearest
     * abyss, on the side facing the player, looking at the pit. The landing column is read top-down
     * with generation (SectionRuntime.generatingReads), so it works before the area was visited.
     */
    private static int abyss(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = source.getPlayer();
        ServerLevel level = source.getLevel();
        if (player == null) {
            source.sendFailure(Component.literal("MaxY: /maxy abyss needs a player."));
            return 0;
        }
        if (!com.maxy.world.MaxYWorldTypes.isAbyssWorld(level)) {
            source.sendFailure(Component.literal("MaxY: this level has no abysses (not a MaxY Abyss world)."));
            return 0;
        }

        com.maxy.world.Abyss.Center center = com.maxy.world.Abyss.get().nearest(player.getBlockX(), player.getBlockZ());
        double dx = player.getX() - center.x();
        double dz = player.getZ() - center.z();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0) {
            dx = 1.0;
            dz = 0.0;
            length = 1.0;
        }
        // The ring's crest: a little past the pit's rim (see Abyss#ring).
        double radius = com.maxy.world.Abyss.TIER_RADIUS[0] + com.maxy.world.Abyss.RING_WIDTH * 0.12;
        int x = (int) Math.floor(center.x() + dx / length * radius);
        int z = (int) Math.floor(center.z() + dz / length * radius);
        int top = level.getMaxBuildHeight() - 1;
        int bottom = Math.max(level.getMinBuildHeight(), 0);
        int ground = SectionRuntime.generatingReads(bottom, top, () -> {
            net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos(x, top, z);
            for (int y = top; y >= bottom; y--) {
                net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos.setY(y));
                if (state.blocksMotion() || !state.getFluidState().isEmpty()) {
                    return y;
                }
            }
            return Integer.MIN_VALUE;
        });
        if (ground == Integer.MIN_VALUE) {
            source.sendFailure(Component.literal("MaxY: no ground found at " + x + ", " + z + "."));
            return 0;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(dx, -dz));
        player.teleportTo(level, x + 0.5D, ground + 1.0D, z + 0.5D, yaw, 20.0F);
        int distance = (int) Math.round(Math.sqrt(Math.pow(x - center.x(), 2) + Math.pow(z - center.z(), 2)));
        source.sendSuccess(() -> Component.literal("MaxY: on the ring of the abyss at " + center.x() + ", " + center.z()
                + " (" + distance + " blocks from its center), at " + x + " " + (ground + 1) + " " + z + "."), false);
        return 1;
    }

    /**
     * Dev: a block column, top-down, run-length encoded, with the biome at each run's top. Reads
     * generate the sections they touch (SectionRuntime.generatingReads), so any height can be dumped.
     */
    private static int column(CommandContext<CommandSourceStack> context, int minY, int maxY) {
        ServerLevel level = context.getSource().getLevel();
        int x = IntegerArgumentType.getInteger(context, "x");
        int z = IntegerArgumentType.getInteger(context, "z");
        int top = Math.min(maxY, level.getMaxBuildHeight() - 1);
        int bottom = Math.max(minY, level.getMinBuildHeight());
        StringBuilder out = new StringBuilder("Column " + x + " " + z + ":");
        SectionRuntime.generatingReads(bottom, top, () -> {
            net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos(x, top, z);
            net.minecraft.world.level.block.Block run = null;
            int runTop = top;
            for (int y = top; y >= bottom - 1; y--) {
                net.minecraft.world.level.block.Block block = y < bottom ? null : level.getBlockState(pos.setY(y)).getBlock();
                if (block != run) {
                    if (run != null) {
                        out.append(" | ").append(runTop).append("..").append(y + 1).append(' ')
                                .append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(run).getPath())
                                .append(" [").append(level.getBiome(pos.setY(runTop)).unwrapKey().map(k -> k.location().getPath()).orElse("?")).append(']');
                    }
                    run = block;
                    runTop = y;
                }
            }
            return null;
        });
        if (level.getChunk(x >> 4, z >> 4) instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
            int[] held = {0};
            com.maxy.section.ColumnSections.forEach(chunk, (sectionY, section) -> held[0]++);
            out.append(" | sections ").append(held[0]).append('/').append(chunk.getSectionsCount())
                    .append(com.maxy.section.ColumnSections.isSparse(chunk) ? " sparse" : " full");
        }
        String text = out.toString();
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    /** Dev: how many blocks of one type a box holds; reads generate the sections they touch. */
    private static int countBlocks(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerLevel level = context.getSource().getLevel();
        net.minecraft.world.level.block.Block block = net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(
                net.minecraft.commands.arguments.ResourceLocationArgument.getId(context, "block"));
        net.minecraft.world.level.levelgen.structure.BoundingBox box = net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(
                net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(context, "from"),
                net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(context, "to"));
        long started = System.nanoTime();
        int count = SectionRuntime.generatingReads(box.minY(), box.maxY(), () -> {
            int found = 0;
            for (net.minecraft.core.BlockPos pos : net.minecraft.core.BlockPos.betweenClosed(
                    box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
                if (level.getBlockState(pos).is(block)) {
                    found++;
                }
            }
            return found;
        });
        long millis = (System.nanoTime() - started) / 1_000_000L;
        context.getSource().sendSuccess(() -> Component.literal("MaxY count " + block + ": " + count + " (" + millis + " ms)"), false);
        return count;
    }

    /**
     * Dev: monster rooms (spawners standing on mossy cobblestone or cobblestone) in a box, and how
     * open each is: air in the 5x3x5 room interior around the spawner (at most 74).
     */
    private static int dungeons(CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerLevel level = context.getSource().getLevel();
        net.minecraft.world.level.levelgen.structure.BoundingBox box = net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(
                net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(context, "from"),
                net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(context, "to"));
        List<String> rooms = SectionRuntime.generatingReads(box.minY() - 1, box.maxY() + 3, () -> {
            List<String> found = new ArrayList<>();
            for (net.minecraft.core.BlockPos pos : net.minecraft.core.BlockPos.betweenClosed(
                    box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
                if (!level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.SPAWNER)) {
                    continue;
                }
                net.minecraft.world.level.block.state.BlockState below = level.getBlockState(pos.below());
                if (!below.is(net.minecraft.world.level.block.Blocks.MOSSY_COBBLESTONE)
                        && !below.is(net.minecraft.world.level.block.Blocks.COBBLESTONE)) {
                    continue;
                }
                int air = 0;
                for (net.minecraft.core.BlockPos inner : net.minecraft.core.BlockPos.betweenClosed(
                        pos.getX() - 2, pos.getY(), pos.getZ() - 2, pos.getX() + 2, pos.getY() + 2, pos.getZ() + 2)) {
                    if (level.getBlockState(inner).isAir()) {
                        air++;
                    }
                }
                found.add(pos.getX() + "," + pos.getY() + "," + pos.getZ() + "=" + air);
            }
            return found;
        });
        double mean = rooms.stream().mapToInt(room -> Integer.parseInt(room.substring(room.indexOf('=') + 1))).average().orElse(0);
        long buried = rooms.stream().filter(room -> Integer.parseInt(room.substring(room.indexOf('=') + 1)) < 37).count();
        String summary = String.format("MaxY dungeons: %d rooms, mean interior air %.1f of 74, %d under half open: %s",
                rooms.size(), mean, buried, String.join(" ", rooms));
        MaxYMod.LOGGER.info(summary);
        context.getSource().sendSuccess(() -> Component.literal(summary), false);
        return rooms.size();
    }

    private static int forcePlayerSection(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal(
                    "MaxY: this form requires a player; provide section coordinates explicitly."));
            return 0;
        }
        return forceSectionAt(
                source,
                SectionPos.blockToSectionCoord(player.getBlockX()),
                SectionPos.blockToSectionCoord(player.getBlockY()),
                SectionPos.blockToSectionCoord(player.getBlockZ()));
    }

    private static int forceSection(CommandContext<CommandSourceStack> context) {
        return forceSectionAt(
                context.getSource(),
                IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"),
                IntegerArgumentType.getInteger(context, "z"));
    }

    private static int forceSectionAt(CommandSourceStack source, int x, int y, int z) {
        ServerLevel level = source.getLevel();
        if (y < level.getMinSection() || y >= level.getMaxSection()) {
            source.sendFailure(Component.literal(
                    "MaxY: section Y must be in [" + level.getMinSection() + ", "
                            + (level.getMaxSection() - 1) + "]."));
            return 0;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        long sectionPos = SectionPos.asLong(x, y, z);
        runtime.updateView(debugViewId(sectionPos), sectionPos, 0);
        source.sendSuccess(() -> Component.literal(
                "MaxY: forced sparse section view at [" + x + ", " + y + ", " + z
                        + "]. Use /maxy sections unforce " + x + " " + y + " " + z
                        + " to remove it."), false);
        return 1;
    }

    private static int unforceSection(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        int x = IntegerArgumentType.getInteger(context, "x");
        int y = IntegerArgumentType.getInteger(context, "y");
        int z = IntegerArgumentType.getInteger(context, "z");
        long sectionPos = SectionPos.asLong(x, y, z);
        runtime.removeView(debugViewId(sectionPos));
        source.sendSuccess(() -> Component.literal(
                "MaxY: removed sparse section view at [" + x + ", " + y + ", " + z + "]."), false);
        return 1;
    }

    private static int rebuildPlayerSection(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal(
                    "MaxY: this form requires a player; provide section coordinates explicitly."));
            return 0;
        }
        return rebuildSectionAt(
                source,
                SectionPos.blockToSectionCoord(player.getBlockX()),
                SectionPos.blockToSectionCoord(player.getBlockY()),
                SectionPos.blockToSectionCoord(player.getBlockZ()));
    }

    private static int rebuildSection(CommandContext<CommandSourceStack> context) {
        return rebuildSectionAt(
                context.getSource(),
                IntegerArgumentType.getInteger(context, "x"),
                IntegerArgumentType.getInteger(context, "y"),
                IntegerArgumentType.getInteger(context, "z"));
    }

    private static int rebuildSectionAt(CommandSourceStack source, int x, int y, int z) {
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        if (y < level.getMinSection() || y >= level.getMaxSection()) {
            source.sendFailure(Component.literal(
                    "MaxY: section Y must be in [" + level.getMinSection() + ", "
                            + (level.getMaxSection() - 1) + "]."));
            return 0;
        }

        long sectionPos = SectionPos.asLong(x, y, z);
        long started = System.nanoTime();
        if (!runtime.rebuildSection(sectionPos)) {
            source.sendFailure(Component.literal(
                    "MaxY: could not rebuild section [" + x + ", " + y + ", " + z
                            + "]; the section is outside the runtime or has no accepted generation request."));
            return 0;
        }
        long elapsedMicros = (System.nanoTime() - started) / 1000L;

        source.sendSuccess(() -> Component.literal(
                "MaxY: rebuilding section [" + x + ", " + y + ", " + z
                        + "] (sync " + String.format(java.util.Locale.ROOT, "%.3f", elapsedMicros / 1000.0D)
                        + "ms). Only this section was invalidated; neighbours are untouched."), false);
        return 1;
    }

    private static UUID debugViewId(long sectionPos) {
        return UUID.nameUUIDFromBytes(
                ("maxy:debug-section-view:" + sectionPos).getBytes(StandardCharsets.UTF_8));
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<SectionRuntime> runtimes = new ArrayList<>(SectionRuntime.all());
        if (runtimes.isEmpty()) {
            source.sendSuccess(() -> Component.literal("MaxY: no section runtimes are registered."), false);
            return 1;
        }

        runtimes.sort((first, second) -> first.getLevel().dimension().location().toString()
                .compareTo(second.getLevel().dimension().location().toString()));
        for (SectionRuntime runtime : runtimes) {
            String dimension = runtime.getLevel().dimension().location().toString();
            SectionRuntime.SectionStats stats = runtime.snapshot();
            SectionRuntime.LoadProof proof = runtime.getLoadProof();
            source.sendSuccess(() -> Component.literal(dimension + " " + describe(stats, proof)), false);
        }

        return 1;
    }

    private static int dump(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SectionRuntime runtime = SectionRuntime.get(source.getLevel());
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        List<Long> sections = new ArrayList<>(runtime.getActiveSections());
        sections.sort(Long::compare);
        int total = sections.size();
        int shown = Math.min(total, MAX_DUMP_ENTRIES);

        source.sendSuccess(() -> Component.literal(
                "MaxY: " + total + " active section(s), showing " + shown + "."), false);
        for (int index = 0; index < shown; index++) {
            long pos = sections.get(index);
            SectionPos sectionPos = SectionPos.of(pos);
            source.sendSuccess(() -> Component.literal(
                    "  [" + sectionPos.x() + ", " + sectionPos.y() + ", " + sectionPos.z() + "]"), false);
        }

        return 1;
    }

    private static int generationDump(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SectionRuntime runtime = SectionRuntime.get(source.getLevel());
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        List<String> lines = runtime.generationDiagnostics();
        MaxYMod.LOGGER.info("MaxY generation dump:\n  {}", String.join("\n  ", lines));
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        source.sendSuccess(() -> Component.literal("MaxY: full dump written to the server log."), false);
        return 1;
    }

    /**
     * Generates a fresh square of chunks to FULL through the level's normal chunk pipeline (vanilla
     * when run with -Dmaxy.forceVanilla=true) and reports {@link com.maxy.section.generation.GenerationTimings}.
     */
    private static int generationBench(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        int radius = IntegerArgumentType.getInteger(context, "radius");
        int offset = IntegerArgumentType.getInteger(context, "offsetChunks");
        com.maxy.section.generation.GenerationTimings.reset();
        long start = System.nanoTime();
        int chunks = 0;
        for (int x = offset - radius; x <= offset + radius; x++) {
            for (int z = offset - radius; z <= offset + radius; z++) {
                level.getChunk(x, z);
                chunks++;
            }
        }
        double elapsedMs = (System.nanoTime() - start) / 1e6;
        List<String> lines = new ArrayList<>(com.maxy.section.generation.GenerationTimings.report(level.getSectionsCount()));
        lines.addAll(com.maxy.section.generation.GenerationTimings.featureReport(level.registryAccess(), level.getSectionsCount(), 25));
        lines.add(String.format("MaxY gen bench done: %d chunks in %.1f ms (%.2f ms/chunk wall, p3=%s)",
                chunks, elapsedMs, elapsedMs / chunks, com.maxy.Config.p3Enabled()));
        MaxYMod.LOGGER.info("MaxY gen bench:\n  {}", String.join("\n  ", lines));
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    /**
     * Same section count (n^3), three arrangements, all requested at once and timed to FEATURES
     * ({@code full}: n x n whole columns instead, every section of the noise range):
     * {@code column} n^3 sections stacked in one column, {@code cube} an n x n x n block,
     * {@code scattered} one section per column, columns 8 chunks apart (no shared neighbours).
     * Columns are loaded first (timed apart). Use a fresh area per run: generated sections are
     * not requested again.
     */
    private static int sectionBench(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        String mode = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "mode");
        int n = IntegerArgumentType.getInteger(context, "n");
        int baseX = IntegerArgumentType.getInteger(context, "chunkX");
        int baseZ = IntegerArgumentType.getInteger(context, "chunkZ");
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }
        int count = n * n * n;
        int baseY = 2; // blocks 32..47: around the surface in most columns
        List<Long> positions = new ArrayList<>();
        switch (mode) {
            case "column" -> {
                for (int i = 0; i < count; i++) {
                    positions.add(SectionPos.asLong(baseX, baseY - count / 2 + i, baseZ));
                }
            }
            case "cube" -> {
                for (int x = 0; x < n; x++) {
                    for (int y = 0; y < n; y++) {
                        for (int z = 0; z < n; z++) {
                            positions.add(SectionPos.asLong(baseX + x, baseY - n / 2 + y, baseZ + z));
                        }
                    }
                }
            }
            case "scattered" -> {
                int side = (int) Math.ceil(Math.sqrt(count));
                for (int i = 0; i < count; i++) {
                    positions.add(SectionPos.asLong(baseX + (i % side) * 8, baseY, baseZ + (i / side) * 8));
                }
            }
            case "full" -> {
                // n x n whole columns: every section of the generator's noise range.
                net.minecraft.world.level.levelgen.NoiseSettings noise = level.getChunkSource().getGenerator()
                        instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator
                        ? generator.generatorSettings().value().noiseSettings() : null;
                int low = noise == null ? level.getMinSection() : SectionPos.blockToSectionCoord(noise.minY());
                int high = noise == null ? level.getMaxSection() - 1 : SectionPos.blockToSectionCoord(noise.minY() + noise.height() - 1);
                for (int x = 0; x < n; x++) {
                    for (int z = 0; z < n; z++) {
                        for (int y = low; y <= high; y++) {
                            positions.add(SectionPos.asLong(baseX + x, y, baseZ + z));
                        }
                    }
                }
            }
            default -> {
                source.sendFailure(Component.literal("MaxY: mode is column, cube, scattered or full."));
                return 0;
            }
        }
        com.maxy.section.generation.GenerationTimings.reset();
        long loadStart = System.nanoTime();
        java.util.Set<Long> columns = new java.util.LinkedHashSet<>();
        for (long pos : positions) {
            columns.add(net.minecraft.world.level.ChunkPos.asLong(SectionPos.x(pos), SectionPos.z(pos)));
        }
        for (long column : columns) {
            // Forced while the bench runs: an unticketed column unloads and cancels its requests.
            level.setChunkForced(net.minecraft.world.level.ChunkPos.getX(column), net.minecraft.world.level.ChunkPos.getZ(column), true);
            level.getChunk(net.minecraft.world.level.ChunkPos.getX(column), net.minecraft.world.level.ChunkPos.getZ(column));
        }
        double loadMs = (System.nanoTime() - loadStart) / 1e6;
        long start = System.nanoTime();
        List<java.util.concurrent.CompletableFuture<?>> futures = new ArrayList<>();
        int skipped = 0;
        for (long pos : positions) {
            java.util.concurrent.CompletableFuture<?> future = runtime.benchGenerate(pos);
            if (future == null) {
                skipped++;
            } else {
                futures.add(future.handle((result, error) -> error));
            }
        }
        double requestMs = (System.nanoTime() - start) / 1e6;
        int requested = futures.size();
        int skippedCount = skipped;
        java.util.concurrent.CompletableFuture.allOf(futures.toArray(java.util.concurrent.CompletableFuture[]::new))
                .whenComplete((ignored, unused) -> {
                    double elapsedMs = (System.nanoTime() - start) / 1e6;
                    long failed = futures.stream().filter(future -> future.join() != null).count();
                    String error = failed == 0 ? null : failed + " failed, first: " + futures.stream()
                            .map(java.util.concurrent.CompletableFuture::join).filter(java.util.Objects::nonNull).findFirst().orElse(null);
                    level.getServer().execute(() -> {
                        for (long column : columns) {
                            level.setChunkForced(net.minecraft.world.level.ChunkPos.getX(column),
                                    net.minecraft.world.level.ChunkPos.getZ(column), false);
                        }
                        List<String> lines = new ArrayList<>();
                        lines.add(String.format("MaxY sbench %s n=%d: %d sections in %d columns, %d requested (%d skipped)%s",
                                mode, n, positions.size(), columns.size(), requested, skippedCount, error == null ? "" : " FAILED: " + error));
                        lines.add(String.format("  column load %.1f ms, request %.1f ms, to FEATURES %.1f ms wall = %.2f ms/section",
                                loadMs, requestMs, elapsedMs, requested == 0 ? 0.0 : elapsedMs / requested));
                        lines.addAll(com.maxy.section.generation.GenerationTimings.report(level.getSectionsCount()));
                        lines.addAll(com.maxy.section.generation.GenerationTimings.featureReport(
                                level.registryAccess(), level.getSectionsCount(), 25));
                        MaxYMod.LOGGER.info("MaxY sbench: {}", String.join(" | ", lines));
                        for (String line : lines) {
                            source.sendSuccess(() -> Component.literal(line), false);
                        }
                    });
                });
        source.sendSuccess(() -> Component.literal("MaxY sbench " + mode + " started: " + requested + " sections."), false);
        return 1;
    }

    private static int generationTiming(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        List<String> lines = new ArrayList<>(com.maxy.section.generation.GenerationTimings.report(
                source.getLevel().getSectionsCount()));
        lines.addAll(com.maxy.section.generation.ChunkStatusTimeline.report());
        SectionRuntime runtime = SectionRuntime.get(source.getLevel());
        if (runtime != null) {
            lines.add(runtime.generationProgress());
        }
        MaxYMod.LOGGER.info("MaxY generation timing:\n  {}", String.join("\n  ", lines));
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static int verify(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        SectionRuntime runtime = SectionRuntime.get(source.getLevel());
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        List<String> problems = runtime.verify();
        if (problems.isEmpty()) {
            source.sendSuccess(() -> Component.literal("MaxY: OK, no section lifecycle issues found."), false);
            return 1;
        }

        source.sendFailure(Component.literal("MaxY: " + problems.size() + " section lifecycle issue(s) found."));
        int shown = Math.min(problems.size(), MAX_VERIFY_ENTRIES);
        for (int index = 0; index < shown; index++) {
            String problem = problems.get(index);
            source.sendFailure(Component.literal("  " + problem));
        }
        if (problems.size() > shown) {
            source.sendFailure(Component.literal("  ... and " + (problems.size() - shown) + " more."));
        }

        return 0;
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

    private static int save(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        try {
            if (source.getServer().saveEverything(true, true, true)) {
                MaxYMod.LOGGER.info("MaxY save complete");
                source.sendSuccess(() -> Component.literal("MaxY: save complete."), false);
                return 1;
            }

            MaxYMod.LOGGER.warn("MaxY save failed");
            source.sendFailure(Component.literal("MaxY: save failed."));
            return 0;
        } catch (Throwable throwable) {
            MaxYMod.LOGGER.error("MaxY save failed", throwable);
            source.sendFailure(Component.literal("MaxY: save failed: " + describeThrowable(throwable)));
            return 0;
        }
    }

    private static int persistUsage(CommandContext<CommandSourceStack> context) {
        context.getSource().sendFailure(Component.literal(
                "MaxY: usage: /maxy persisttest setup|check|clear"));
        return 0;
    }

    private static int persistSetup(CommandContext<CommandSourceStack> context) {
        return MaxYPersistTest.setup(context.getSource());
    }

    private static int persistCheck(CommandContext<CommandSourceStack> context) {
        return MaxYPersistTest.check(context.getSource());
    }

    private static int persistClear(CommandContext<CommandSourceStack> context) {
        return MaxYPersistTest.clear(context.getSource());
    }

    private static int dim(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("MaxY: this command must be run by a player."));
            return 0;
        }

        ServerLevel target = source.getServer().getLevel(TALL_DIMENSION);
        if (target == null) {
            source.sendFailure(Component.literal("MaxY: dimension maxy:maxy_tall is not loaded."));
            return 0;
        }

        player.teleportTo(target, 0.5D, 128.0D, 0.5D, player.getYRot(), player.getXRot());
        source.sendSuccess(() -> Component.literal("MaxY: teleported to maxy:maxy_tall at 0.5, 128, 0.5."), false);
        return 1;
    }

    private static String describe(SectionRuntime.SectionStats stats, SectionRuntime.LoadProof proof) {
        return "columns=" + stats.columns()
                + " maxPerColumn=" + proof.maxActiveSectionsPerColumn() + "/" + proof.sectionsCount()
                + " columnsAtCapacity=" + proof.columnsAtCapacity()
                + " active=" + stats.activeSections()
                + " holders=" + stats.holders()
                + " visible=" + stats.visibleHolders()
                + " pendingUnloads=" + stats.pendingUnloads()
                + " store=" + stats.storeSections()
                + " storeChunks=" + stats.storeChunks()
                + " players=" + stats.players()
                + " forcedViews=" + stats.forcedViews()
                + " tickets=" + stats.tickets()
                + " tick=" + stats.tickCount()
                + " lastTick=" + String.format("%.3f", stats.lastTickNanos() / 1_000_000.0D) + "ms"
                + " randomTickCalls=" + stats.randomTickCalls()
                + " randomTickSections=" + stats.randomTickSections();
    }

    private static String describeThrowable(Throwable throwable) {
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
