package com.maxy.command;

import java.util.ArrayList;
import java.util.List;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;
import com.maxy.selftest.MaxYSelfTest;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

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
                        .then(Commands.literal("compat").executes(MaxYCommands::compat))
                        .then(Commands.literal("verify").executes(MaxYCommands::verify)))
                .then(Commands.literal("selftest").executes(MaxYCommands::selftest))
                .then(Commands.literal("dim").executes(MaxYCommands::dim)));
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

    private static int compat(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this level."));
            return 0;
        }

        if (!Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            source.sendFailure(Component.literal("MaxY: getSections compatibility mode is disabled."));
            return 0;
        }

        BlockPos blockPos = BlockPos.containing(source.getPosition());
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(blockPos.getX()),
                SectionPos.blockToSectionCoord(blockPos.getZ()));
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        runtime.enterCompatMode(chunk);

        boolean compat = runtime.isCompatColumn(chunkPos.toLong());
        source.sendSuccess(() -> Component.literal("MaxY: chunk " + chunkPos.x + "," + chunkPos.z
                + " compat=" + compat + " sections=" + chunk.getSectionsCount()), false);
        return compat ? 1 : 0;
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
                + " compatColumns=" + stats.compatColumns()
                + " maxPerColumn=" + proof.maxActiveSectionsPerColumn() + "/" + proof.sectionsCount()
                + " columnsAtCapacity=" + proof.columnsAtCapacity()
                + " guardHits=" + proof.columnGuardHits()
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
}
