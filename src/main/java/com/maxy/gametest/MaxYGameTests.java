package com.maxy.gametest;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.network.SectionNetwork;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionHolder;
import com.maxy.section.generation.VanillaSectionGenerationAdapter;
import com.maxy.section.SectionLevel;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.SectionTicketType;
import com.maxy.section.store.ColumnStore;
import com.maxy.section.store.SectionData;
import com.maxy.selftest.MaxYPersistTest;
import com.maxy.selftest.MaxYSelfTest;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class MaxYGameTests {
    private static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(
            Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));

    private MaxYGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void tallDimensionExists(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer().getLevel(TALL_DIMENSION);
        if (tall != null) {
            helper.assertTrue(tall.getHeight() == 1024, "Expected maxy_tall height 1024, got " + tall.getHeight());
            helper.assertTrue(
                    tall.getMinBuildHeight() == -64,
                    "Expected maxy_tall min build height -64, got " + tall.getMinBuildHeight());
            helper.succeed();
            return;
        }

        DimensionType dimensionType = helper.getLevel()
                .getServer()
                .registryAccess()
                .registryOrThrow(Registries.DIMENSION_TYPE)
                .get(ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall"));
        if (dimensionType == null) {
            helper.fail("Dimension type maxy:maxy_tall is missing");
            return;
        }

        helper.assertTrue(
                dimensionType.height() == 1024,
                "Expected maxy_tall height 1024, got " + dimensionType.height());
        helper.assertTrue(
                dimensionType.minY() == -64,
                "Expected maxy_tall min build height -64, got " + dimensionType.minY());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void runtimeTracksActiveSections(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        int radiusY = Math.min(2, SectionRuntime.maxVerticalRadius(level.getSectionsCount()));
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 200);
        int centerX = chunkPos.x;
        int centerY = 4;
        int centerZ = chunkPos.z;
        long center = SectionPos.asLong(centerX, centerY, centerZ);
        long outsideColumn = SectionPos.asLong(centerX + 1, centerY, centerZ);
        UUID playerId = UUID.randomUUID();

        try {
            runtime.updateView(playerId, center, 2);
            runtime.tick();
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                int sectionY = centerY + dy;
                if (sectionY < minSection || sectionY >= maxSection) {
                    continue;
                }

                long sectionPos = SectionPos.asLong(centerX, sectionY, centerZ);
                helper.assertTrue(
                        runtime.isActive(sectionPos),
                        "Expected loaded column section " + sectionPos + " to be active after updateView");
            }
            helper.assertFalse(
                    runtime.isActive(outsideColumn),
                    "Sections in unloaded columns must not be active");
            helper.assertTrue(
                    runtime.hasTicket(outsideColumn, SectionTicketType.PLAYER),
                    "The view must still track sections in unloaded columns");
            helper.assertTrue(
                    runtime.snapshot().holders() > 0,
                    "Expected holders to be created for source tickets");
            int expectedWindow = 2 * radiusY + 1;
            SectionRuntime.LoadProof proof = runtime.getLoadProof();
            helper.assertTrue(
                    proof.maxActiveSectionsPerColumn() == expectedWindow,
                    "Expected the explicit vertical window " + expectedWindow + " to be active, got "
                            + proof.maxActiveSectionsPerColumn());
            helper.assertTrue(
                    proof.columnsAtCapacity() == 0,
                    "A " + expectedWindow + "-section window must not be reported at column capacity");

            Set<Long> activeSections = runtime.getActiveSections();
            helper.assertTrue(
                    activeSections.size() == runtime.getActiveSectionCount(),
                    "getActiveSections and getActiveSectionCount must agree");
            for (long sectionPos : activeSections) {
                helper.assertTrue(
                        runtime.isActive(sectionPos),
                        "Active section " + sectionPos + " must be derived from an active holder");
            }

            runtime.removeView(playerId);
            runtime.tick();
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                int sectionY = centerY + dy;
                if (sectionY < minSection || sectionY >= maxSection) {
                    continue;
                }

                long sectionPos = SectionPos.asLong(centerX, sectionY, centerZ);
                helper.assertFalse(
                        runtime.isActive(sectionPos),
                        "Expected loaded column section " + sectionPos + " to be inactive after removeView");
            }
            helper.assertFalse(
                    runtime.hasTicket(outsideColumn, SectionTicketType.PLAYER),
                    "Removing the view must remove tickets from unloaded columns too");
        } finally {
            runtime.removeView(playerId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void viewWindowEqualsExplicitRadiusNotSectionsCount(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1150);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        int centerY = 4;
        UUID viewId = UUID.randomUUID();

        try {
            for (int radius : new int[] {2, 3}) {
                runtime.updateView(viewId, SectionPos.asLong(chunkX, centerY, chunkZ), radius);
                runtime.tick();

                int expectedWindow = 2 * radius + 1;
                SectionRuntime.LoadProof proof = runtime.getLoadProof();
                helper.assertTrue(
                        proof.maxActiveSectionsPerColumn() == expectedWindow,
                        "Radius " + radius + " must activate exactly " + expectedWindow
                                + " sections, got " + proof.maxActiveSectionsPerColumn());
                helper.assertTrue(
                        proof.columnsAtCapacity() == 0,
                        "Radius " + radius + " must not be reported at column capacity");

                int activeInColumn = 0;
                for (int sectionY = level.getMinSection(); sectionY < level.getMaxSection(); sectionY++) {
                    if (runtime.isActive(SectionPos.asLong(chunkX, sectionY, chunkZ))) {
                        activeInColumn++;
                    }
                }
                helper.assertTrue(
                        activeInColumn == expectedWindow,
                        "Radius " + radius + " must activate " + expectedWindow
                                + " sections in the column, got " + activeInColumn);
            }
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void multiViewColumnCapacityIsReported(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1200);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        int sectionsCount = level.getSectionsCount();
        List<UUID> viewIds = new ArrayList<>();

        try {
            for (int sectionY = level.getMinSection(); sectionY < level.getMaxSection(); sectionY++) {
                UUID viewId = UUID.randomUUID();
                viewIds.add(viewId);
                runtime.updateView(viewId, SectionPos.asLong(chunkX, sectionY, chunkZ), 0);
            }
            runtime.tick();

            SectionRuntime.LoadProof full = runtime.getLoadProof();
            helper.assertTrue(
                    full.maxActiveSectionsPerColumn() == sectionsCount,
                    "One radius-0 view per section must activate the full column, got "
                            + full.maxActiveSectionsPerColumn() + "/" + sectionsCount);
            helper.assertTrue(
                    full.columnsAtCapacity() == 1,
                    "The full column must be reported once at capacity, got " + full.columnsAtCapacity());

            int removed = 0;
            for (int index = 0; index < viewIds.size(); index += 2) {
                runtime.removeView(viewIds.get(index));
                removed++;
            }
            runtime.tick();

            int remaining = viewIds.size() - removed;
            SectionRuntime.LoadProof partial = runtime.getLoadProof();
            helper.assertTrue(
                    partial.maxActiveSectionsPerColumn() == remaining,
                    "Removing half the views must leave " + remaining + " active sections, got "
                            + partial.maxActiveSectionsPerColumn());
            helper.assertTrue(
                    partial.columnsAtCapacity() == 0,
                    "A partial column must not be reported at capacity, got " + partial.columnsAtCapacity());
        } finally {
            for (UUID viewId : viewIds) {
                runtime.removeView(viewId);
            }
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void forcedChunkActivatesColumnSections(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 100;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 100;
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);

        runtime.tick();
        int forcedViewsBefore = runtime.snapshot().forcedViews();
        int verticalRadius = Math.min(
                level.getServer().getPlayerList().getViewDistance(),
                SectionRuntime.maxVerticalRadius(level.getSectionsCount()));

        try {
            helper.assertTrue(
                    level.setChunkForced(chunkX, chunkZ, true),
                    "Expected setChunkForced to add chunk " + chunkX + "," + chunkZ);
            helper.assertTrue(
                    level.getForcedChunks().contains(chunkKey),
                    "Expected chunk " + chunkX + "," + chunkZ + " in the vanilla forced chunk set");

            LevelChunk forcedChunk = level.getChunk(chunkX, chunkZ);
            int surfaceY = forcedChunk.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8);
            int centerSection = Math.max(
                    minSection,
                    Math.min(maxSection - 1, SectionPos.blockToSectionCoord(surfaceY)));
            int expectedMin = Math.max(minSection, centerSection - verticalRadius);
            int expectedMax = Math.min(maxSection - 1, centerSection + verticalRadius);

            runtime.tick();
            helper.assertTrue(
                    runtime.snapshot().forcedViews() == forcedViewsBefore + 1,
                    "Expected one forced view for chunk " + chunkX + "," + chunkZ
                            + ", got " + runtime.snapshot().forcedViews());
            int activeInColumn = 0;
            for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
                long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
                if (sectionY >= expectedMin && sectionY <= expectedMax) {
                    helper.assertTrue(
                            runtime.isActive(sectionPos),
                            "Expected forced chunk section " + sectionY + " to be active");
                    activeInColumn++;
                } else {
                    helper.assertFalse(
                            runtime.isActive(sectionPos),
                            "Expected forced chunk section " + sectionY + " to stay inactive");
                }
            }
            helper.assertTrue(
                    activeInColumn == expectedMax - expectedMin + 1,
                    "Expected " + (expectedMax - expectedMin + 1) + " active sections in the forced column, got "
                            + activeInColumn);
            helper.assertTrue(
                    runtime.getLoadProof().columnsAtCapacity() == 0,
                    "A forced view narrower than the column must not be reported at capacity");
        } finally {
            level.setChunkForced(chunkX, chunkZ, false);
            runtime.tick();
        }

        helper.assertFalse(
                level.getForcedChunks().contains(chunkKey),
                "Expected chunk " + chunkX + "," + chunkZ + " to leave the vanilla forced chunk set");
        helper.assertTrue(
                runtime.snapshot().forcedViews() == forcedViewsBefore,
                "Expected forced views to return to " + forcedViewsBefore
                        + ", got " + runtime.snapshot().forcedViews());
        for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
            long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "Expected forced chunk section " + sectionY + " to become inactive");
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void overlappingViewsShareOnePlayerTicket(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1000);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 3;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        UUID firstViewId = UUID.randomUUID();
        UUID secondViewId = UUID.randomUUID();

        try {
            runtime.updateView(firstViewId, sectionPos, 0);
            runtime.updateView(secondViewId, sectionPos, 0);
            runtime.tick();

            helper.assertTrue(runtime.isActive(sectionPos), "Expected the overlapping section to be active");
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Expected a PLAYER ticket at " + sectionPos);
            helper.assertTrue(
                    runtime.getTicketCount(sectionPos) == 3,
                    "Overlapping views must share one PLAYER view, simulation, and block-simulation ticket, got "
                            + runtime.getTicketCount(sectionPos));
            helper.assertTrue(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the active section to have a holder");

            runtime.removeView(firstViewId);
            runtime.tick();

            helper.assertTrue(
                    runtime.isActive(sectionPos),
                    "Removing one of two overlapping views must keep the section active");
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Removing one view must keep the shared PLAYER ticket");
            helper.assertTrue(
                    runtime.getTicketCount(sectionPos) == 3,
                    "Expected the shared layered view tickets to survive one view removal, got "
                            + runtime.getTicketCount(sectionPos));
            helper.assertTrue(
                    runtime.hasSectionHolder(sectionPos),
                    "The holder must survive while another view still covers the section");

            runtime.removeView(secondViewId);
            awaitNoTickets(runtime, sectionPos);
            awaitSectionUnloaded(runtime, sectionPos);

            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "Expected the section to become inactive after the final view removal");
            helper.assertFalse(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Expected the PLAYER ticket to be removed with the last view");
            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the holder to unload after the last view is removed; tickets="
                            + runtime.getTicketCount(sectionPos)
                            + ", access=" + runtime.hasTicket(sectionPos, SectionTicketType.ACCESS)
                            + ", active=" + runtime.isActive(sectionPos)
                            + ", pendingUnloads=" + runtime.snapshot().pendingUnloads());
        } finally {
            runtime.removeView(firstViewId);
            runtime.removeView(secondViewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void movingViewFromBottomToTopKeepsNewSectionsActive(GameTestHelper helper) {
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

        int sectionsCount = level.getSectionsCount();
        int horizontalRadius = level.getServer().getPlayerList().getViewDistance();
        int verticalRadius = Math.min(horizontalRadius, SectionRuntime.maxVerticalRadius(sectionsCount));
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        int topCenterY = maxSection - 1;
        int bottomCenterY = Math.min(topCenterY, minSection + verticalRadius);
        if (bottomCenterY >= topCenterY) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1100);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        long bottomCenter = SectionPos.asLong(chunkX, bottomCenterY, chunkZ);
        long topCenter = SectionPos.asLong(chunkX, topCenterY, chunkZ);
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, bottomCenter);
            runtime.tick();
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(chunkX, bottomCenterY, chunkZ)),
                    "Expected the bottom view center to be active before moving");

            runtime.updateView(viewId, topCenter);
            runtime.tick();

            int expectedMin = Math.max(minSection, topCenterY - verticalRadius);
            int expectedMax = Math.min(maxSection - 1, topCenterY + verticalRadius);
            int expectedWindow = expectedMax - expectedMin + 1;
            for (int attempt = 0; attempt < 20; attempt++) {
                runtime.tick();
            }

            int activeInColumn = 0;
            for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
                long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
                if (sectionY >= expectedMin && sectionY <= expectedMax) {
                    helper.assertTrue(
                            runtime.isActive(sectionPos),
                            "Expected top view section " + sectionY + " to be active after moving the view");
                    activeInColumn++;
                } else {
                    helper.assertFalse(
                            runtime.isActive(sectionPos),
                            "Expected section " + sectionY + " outside the top view to be inactive");
                }
            }
            helper.assertTrue(
                    activeInColumn == expectedWindow,
                    "Expected " + expectedWindow + " active sections after moving the view, got "
                            + activeInColumn);
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(chunkX, topCenterY, chunkZ)),
                    "Expected the new top view center to stay active");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void layeredViewSeparatesEntityBlockAndViewOnlySections(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1050);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int centerY = chunk.getMaxSection() - 10;
        long centerPos = SectionPos.asLong(chunkPos.x, centerY, chunkPos.z);
        long blockOnlyPos = SectionPos.asLong(chunkPos.x, centerY + 2, chunkPos.z);
        long viewOnlyPos = SectionPos.asLong(chunkPos.x, centerY + 3, chunkPos.z);
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, centerPos, 3, 1);
            runtime.tick();

            helper.assertTrue(runtime.isActive(centerPos), "Expected the center section to be entity-active");
            helper.assertTrue(runtime.isBlockTicking(centerPos), "Expected the center section to be block-ticking");
            helper.assertTrue(runtime.isSectionLoaded(centerPos), "Expected the center section to be materialized");

            helper.assertFalse(runtime.isActive(blockOnlyPos), "Expected the simulation ring to be non-entity-active");
            helper.assertTrue(runtime.isBlockTicking(blockOnlyPos), "Expected the simulation ring to be block-ticking");
            helper.assertTrue(runtime.isSectionLoaded(blockOnlyPos), "Expected the simulation ring to be loaded");

            helper.assertFalse(runtime.isActive(viewOnlyPos), "Expected the view-only section to be non-entity-active");
            helper.assertFalse(runtime.isBlockTicking(viewOnlyPos), "Expected the view-only section to be non-block-ticking");
            helper.assertTrue(runtime.isSectionLoaded(viewOnlyPos), "Expected the view-only section to remain loaded");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void simulationRadiusAtOrAboveViewActivatesWholeView(GameTestHelper helper) {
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
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1060);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int centerY = chunk.getMaxSection() - 10;
        long centerPos = SectionPos.asLong(chunkPos.x, centerY, chunkPos.z);
        long edgePos = SectionPos.asLong(chunkPos.x, centerY + 3, chunkPos.z);
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, centerPos, 3, 5);
            runtime.tick();

            helper.assertTrue(runtime.isActive(centerPos), "Expected the center to stay entity-active");
            helper.assertTrue(runtime.isActive(edgePos), "Simulation radius above view must activate the whole view");
            helper.assertTrue(runtime.isBlockTicking(edgePos), "Expected the whole view to be block-ticking");
            helper.assertTrue(runtime.isSectionLoaded(edgePos), "Expected the whole view to remain loaded");

            runtime.updateView(viewId, centerPos, 3, 3);
            runtime.tick();
            helper.assertTrue(runtime.isActive(edgePos), "Equal simulation and view radii must activate the whole view");
            helper.assertTrue(runtime.isBlockTicking(edgePos), "Equal simulation and view radii must block-tick the whole view");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void forcedAndPlayerViewsKeepSeparateTickets(GameTestHelper helper) {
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
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 1200;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 1200;
        UUID playerViewId = UUID.randomUUID();
        boolean forced = false;

        try {
            helper.assertTrue(
                    level.setChunkForced(chunkX, chunkZ, true),
                    "Expected setChunkForced to add chunk " + chunkX + "," + chunkZ);
            forced = true;

            LevelChunk forcedChunk = level.getChunk(chunkX, chunkZ);
            int surfaceY = forcedChunk.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8);
            int sectionY = Math.max(
                    level.getMinSection(),
                    Math.min(level.getMaxSection() - 1, SectionPos.blockToSectionCoord(surfaceY)));
            long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);

            runtime.tick();
            helper.assertTrue(runtime.isActive(sectionPos), "Expected the forced view to activate the section");
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.FORCED),
                    "Expected a FORCED ticket at " + sectionPos);
            helper.assertFalse(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Forced views must not create PLAYER tickets");
            int forcedOnlyTickets = runtime.getTicketCount(sectionPos);

            runtime.updateView(playerViewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Expected a PLAYER ticket at " + sectionPos);
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.FORCED),
                    "Expected the FORCED ticket to survive the overlapping player view");
            helper.assertTrue(
                    runtime.getTicketCount(sectionPos) == forcedOnlyTickets + 3,
                    "Forced and player views must keep separate layered tickets, got "
                            + runtime.getTicketCount(sectionPos));

            runtime.removeView(playerViewId);
            runtime.tick();
            helper.assertFalse(
                    runtime.hasTicket(sectionPos, SectionTicketType.PLAYER),
                    "Removing the player view must remove its PLAYER ticket");
            helper.assertTrue(
                    runtime.hasTicket(sectionPos, SectionTicketType.FORCED),
                    "Removing the player view must keep the FORCED ticket");
            helper.assertTrue(
                    runtime.isActive(sectionPos),
                    "The forced view must keep the section active");

            level.setChunkForced(chunkX, chunkZ, false);
            forced = false;
            awaitNoTickets(runtime, sectionPos);
            helper.assertFalse(
                    runtime.hasTicket(sectionPos, SectionTicketType.FORCED),
                    "Removing the forced chunk must remove its FORCED ticket");
            helper.assertFalse(runtime.isActive(sectionPos), "Expected the section to become inactive");
            helper.assertFalse(
                    runtime.hasSectionHolder(sectionPos),
                    "Expected the holder to unload after both views are gone");
        } finally {
            runtime.removeView(playerViewId);
            if (forced) {
                level.setChunkForced(chunkX, chunkZ, false);
            }
            runtime.tick();
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void playerViewClampsToLevelHeight(GameTestHelper helper) {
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

        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1400);
        int sectionX = chunkPos.x;
        int sectionZ = chunkPos.z;
        UUID playerId = UUID.randomUUID();
        long aboveTop = SectionPos.asLong(sectionX, maxSection, sectionZ);
        long belowBottom = SectionPos.asLong(sectionX, minSection - 1, sectionZ);

        try {
            runtime.updateView(playerId, SectionPos.asLong(sectionX, maxSection + 10, sectionZ), 4);
            runtime.tick();
            assertActiveSectionsWithinHeight(helper, runtime, level);
            helper.assertFalse(
                    runtime.isActive(aboveTop),
                    "Expected section above the level height to stay inactive");
            helper.assertFalse(
                    runtime.hasTicket(aboveTop, SectionTicketType.PLAYER),
                    "Sections above the level height must not get a PLAYER ticket");
            helper.assertFalse(
                    runtime.isSectionLoaded(aboveTop),
                    "Sections above the level height must not materialize section data");
            helper.assertTrue(
                    runtime.getStore().get(aboveTop) == null,
                    "Sections above the level height must not create SectionStore data");
            helper.assertFalse(
                    runtime.hasSectionHolder(aboveTop),
                    "Sections above the level height must not create holder rows");
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(sectionX, maxSection - 1, sectionZ)),
                    "Expected the clamped top section to be active");

            runtime.updateView(playerId, SectionPos.asLong(sectionX, minSection - 10, sectionZ), 4);
            runtime.tick();
            assertActiveSectionsWithinHeight(helper, runtime, level);
            helper.assertFalse(
                    runtime.isActive(belowBottom),
                    "Expected section below the level height to stay inactive");
            helper.assertFalse(
                    runtime.hasTicket(belowBottom, SectionTicketType.PLAYER),
                    "Sections below the level height must not get a PLAYER ticket");
            helper.assertFalse(
                    runtime.isSectionLoaded(belowBottom),
                    "Sections below the level height must not materialize section data");
            helper.assertTrue(
                    runtime.getStore().get(belowBottom) == null,
                    "Sections below the level height must not create SectionStore data");
            helper.assertFalse(
                    runtime.hasSectionHolder(belowBottom),
                    "Sections below the level height must not create holder rows");
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(sectionX, minSection, sectionZ)),
                    "Expected the clamped bottom section to be active");
        } finally {
            runtime.removeView(playerId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void sectionBlockDataRoundTripsThroughStore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 300);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 3;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);
        LevelChunkSection placed = chunk.getSection(index);
        helper.assertTrue(
                placed != null && !placed.hasOnlyAir(),
                "Expected the placed stone to be visible before activation");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected stone at " + blockPos);

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos, 0);
        runtime.tick();

        LevelChunkSection active = chunk.getSection(index);
        helper.assertTrue(
                active != null && !active.hasOnlyAir(),
                "Expected the active section to be materialized");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Materialized section lost the placed stone");

        LevelChunkSection[] randomTickSections = runtime.getSectionsForRandomTick(chunk);
        helper.assertTrue(
                randomTickSections.length == 1,
                "Expected random ticks to include exactly the active source section, got "
                        + randomTickSections.length);
        assertBlockTickingSections(helper, runtime, chunk, randomTickSections);
        boolean targetTicked = false;
        for (int tickIndex = 0; tickIndex < randomTickSections.length; tickIndex++) {
            if (runtime.getRandomTickSectionY(tickIndex) == sectionY) {
                targetTicked = true;
            }
        }
        helper.assertTrue(
                targetTicked,
                "Expected the random tick sections to include Y " + sectionY);

        runtime.removeView(playerId);
        awaitNoTickets(runtime, sectionPos);

        helper.assertTrue(
                runtime.getSectionsForRandomTick(chunk).length == 0,
                "Inactive holders must not be included in random ticks");

        helper.assertFalse(
                runtime.isSectionLoaded(sectionPos),
                "Expected the inactive section to be unloaded");
        LevelChunkSection unloaded = chunk.getSection(index);
        helper.assertTrue(
                unloaded != null && unloaded.hasOnlyAir(),
                "Expected the inactive section to be dematerialized into SectionStore");
        SectionData stored = runtime.getStore().get(sectionPos);
        if (stored == null || stored.getSection() == null) {
            helper.fail("Expected the unloaded section to keep its stored payload");
            return;
        }

        helper.assertTrue(stored.getAccess() == null, "Unloaded section data must not keep a live access");
        helper.assertTrue(
                stored.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                "Expected the stored section to keep the placed stone");

        BlockPos dirtPos = blockPos.offset(2, 0, 0);
        level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
        helper.assertTrue(
                runtime.isSectionLoaded(sectionPos),
                "Expected writing to load the unloaded section");
        helper.assertTrue(
                level.getBlockState(dirtPos).is(Blocks.DIRT),
                "Expected dirt written into the loaded section shell");

        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected SectionStore to restore the placed stone");
        helper.assertTrue(
                level.getBlockState(dirtPos).is(Blocks.DIRT),
                "Expected dirt written into the loaded shell to survive materialization");

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        releaseTestChunk(level, chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void getSectionsReturnsVanillaSizedArrayWithoutMaterializing(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 600);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 6;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);
        UUID playerId = UUID.randomUUID();

        try {
            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "Test section should start inactive: " + sectionPos);

            level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);
            runtime.updateView(playerId, sectionPos);
            runtime.tick();
            runtime.removeView(playerId);
            awaitNoTickets(runtime, sectionPos);

            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "Expected the test section to be unloaded before getSections()");
            LevelChunkSection unloaded = chunk.getSection(index);
            helper.assertTrue(
                    unloaded != null && unloaded.hasOnlyAir(),
                    "Expected the test section to be dematerialized before getSections()");

            SectionData stored = runtime.getStore().get(sectionPos);
            if (stored == null || stored.getSection() == null) {
                helper.fail("Expected the unloaded section data to stay in SectionStore");
                return;
            }

            helper.assertTrue(stored.getAccess() == null, "The unloaded section must have no live access");
            helper.assertTrue(
                    stored.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Expected the stored section to keep the placed stone");

            long storageLoadsBefore = runtime.getStore().getStorageLoadCount();
            Set<Long> activeBefore = runtime.getActiveSections();

            LevelChunkSection[] sections = chunk.getSections();

            helper.assertTrue(
                    sections.length == level.getSectionsCount(),
                    "Expected a vanilla-sized section array of " + level.getSectionsCount()
                            + ", got " + sections.length);
            helper.assertTrue(
                    sections[index] != null && sections[index].hasOnlyAir(),
                    "Expected the unloaded section slot to stay an empty placeholder after getSections()");
            helper.assertFalse(
                    runtime.isSectionLoaded(sectionPos),
                    "getSections() must not load the unloaded section");
            helper.assertTrue(
                    chunk.getSection(index).hasOnlyAir(),
                    "getSections() must not materialize the unloaded section into the chunk");
            helper.assertTrue(
                    runtime.getStore().getStorageLoadCount() == storageLoadsBefore,
                    "getSections() must not load section data from SectionStore");
            helper.assertTrue(
                    runtime.getStore().get(sectionPos) == stored && stored.getAccess() == null,
                    "getSections() must not attach a live section access");
            helper.assertTrue(
                    stored.getSection().getBlockState(8, 8, 8).is(Blocks.STONE),
                    "getSections() must not discard the stored section payload");
            helper.assertTrue(
                    runtime.getActiveSections().equals(activeBefore),
                    "getSections() must not change the active section set");
            helper.assertFalse(
                    runtime.isActive(sectionPos),
                    "getSections() must not activate the unloaded section");

            level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        } finally {
            runtime.removeView(playerId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void blockEntityRoundTripsThroughStore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 400);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 12;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        level.setBlock(blockPos, Blocks.CHEST.defaultBlockState(), 3);
        BlockEntity placed = chunk.getBlockEntity(blockPos);
        if (!(placed instanceof ChestBlockEntity chest)) {
            helper.fail("Expected a chest block entity at " + blockPos + ", got " + placed);
            return;
        }

        chest.setItem(0, new ItemStack(Items.DIAMOND, 3));
        chest.setChanged();
        CompoundTag saved = chest.saveWithFullMetadata(level.registryAccess());
        String savedId = saved.getString("id");
        helper.assertTrue(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected the chest to be registered in the chunk before activation");

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        helper.assertTrue(
                chunk.getBlockEntity(blockPos) instanceof ChestBlockEntity,
                "Expected the chest to stay materialized while the section is active");
        helper.assertTrue(
                runtime.blockEntitiesInLoadedSections(chunk).containsKey(blockPos),
                "Expected the loaded-section block-entity index to expose the active chest");

        runtime.removeView(playerId);
        awaitNoTickets(runtime, sectionPos);
        helper.assertFalse(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected the chest to be moved out of the chunk when the section becomes inactive");
        helper.assertFalse(
                runtime.blockEntitiesInLoadedSections(chunk).containsKey(blockPos),
                "Expected the loaded-section block-entity index to hide the inactive chest");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.CHEST),
                "Expected dormant read-through to expose the stored chest");

        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        BlockEntity restored = chunk.getBlockEntity(blockPos);
        if (!(restored instanceof ChestBlockEntity restoredChest)) {
            helper.fail("Expected the chest to be restored from SectionStore, got " + restored);
            return;
        }

        ItemStack stack = restoredChest.getItem(0);
        helper.assertTrue(
                stack.is(Items.DIAMOND) && stack.getCount() == 3,
                "Expected 3 diamonds after the block entity round trip, got " + stack);
        CompoundTag restoredTag = restoredChest.saveWithFullMetadata(level.registryAccess());
        helper.assertTrue(
                savedId.equals(restoredTag.getString("id")),
                "Expected block entity id " + savedId + ", got " + restoredTag.getString("id"));

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        releaseTestChunk(level, chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void maskedChunkPacketCarriesLoadedSectionMask(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()
                || !Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 850);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 10;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos blockPos = new BlockPos(
                chunkPos.getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunkPos.getMinBlockZ() + 8);
        UUID viewId = UUID.randomUUID();

        try {
            level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);
            runtime.updateView(viewId, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isSectionLoaded(sectionPos), "Expected the test section to be loaded");

            ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(
                    chunk,
                    level.getLightEngine(),
                    null,
                    null);
            CompoundTag heightmaps = packet.getChunkData().getHeightmaps();
            helper.assertTrue(
                    heightmaps.contains(SectionNetwork.SECTION_INDICES_KEY, Tag.TAG_INT_ARRAY),
                    "Expected the packet to carry sparse section indices");
            int[] indices = heightmaps.getIntArray(SectionNetwork.SECTION_INDICES_KEY);
            byte[] flags = heightmaps.getByteArray(SectionNetwork.SECTION_FLAGS_KEY);
            int[] lengths = heightmaps.getIntArray(SectionNetwork.SECTION_LENGTHS_KEY);
            BitSet loaded = runtime.snapshotLoadedSections(chunk);
            helper.assertTrue(loaded.cardinality() > 0, "Expected at least one loaded section");
            helper.assertTrue(
                    indices.length == loaded.cardinality(),
                    "Expected one sparse entry per loaded section, got " + indices.length);
            helper.assertTrue(flags.length == indices.length, "Expected one flag per sparse entry");
            helper.assertTrue(lengths.length == indices.length, "Expected one length per sparse entry");

            int sectionBytes = 0;
            for (int entry = 0; entry < indices.length; entry++) {
                int index = indices[entry];
                helper.assertTrue(index >= 0 && index < chunk.getSectionsCount(), "Invalid section index");
                helper.assertTrue(loaded.get(index), "Sparse entry must point at a loaded section");
                helper.assertTrue(
                        (flags[entry] & SectionNetwork.SECTION_MASK_LOADED) != 0,
                        "Sparse entry must be marked loaded");
                helper.assertTrue(lengths[entry] > 0, "Expected loaded sections to carry serialized bytes");
                sectionBytes += lengths[entry];
            }

            helper.assertTrue(
                    packet.getChunkData().getReadBuffer().readableBytes() == sectionBytes,
                    "Expected the sparse section buffer to match the stored lengths");

            LevelChunk merged = new LevelChunk(level, chunkPos);
            merged.replaceWithPacketData(
                    packet.getChunkData().getReadBuffer(),
                    packet.getChunkData().getHeightmaps(),
                    output -> {
                    });

            int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
            helper.assertTrue(
                    merged.getSection(sectionIndex).getBlockState(8, 8, 8).is(Blocks.STONE),
                    "Expected the masked packet merge to restore the changed section");
            for (int index = 0; index < merged.getSectionsCount(); index++) {
                if (!loaded.get(index)) {
                    helper.assertTrue(
                            merged.getSection(index).hasOnlyAir(),
                            "Expected absent section " + index + " to merge as air");
                }
            }
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void pendingBlockEntityDoesNotSurviveAsDummy(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 800);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 18;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos blockPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        level.setBlock(blockPos, Blocks.CHEST.defaultBlockState(), 3);
        BlockEntity placed = chunk.getBlockEntity(blockPos);
        if (!(placed instanceof ChestBlockEntity chest)) {
            helper.fail("Expected a chest block entity at " + blockPos + ", got " + placed);
            return;
        }

        chest.setItem(0, new ItemStack(Items.DIAMOND, 2));
        chest.setChanged();
        CompoundTag pendingTag = chest.saveWithFullMetadata(level.registryAccess());
        chunk.removeBlockEntity(blockPos);
        chunk.setBlockEntityNbt(pendingTag);

        helper.assertFalse(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected the test chest to have no live block entity before dematerialization");
        helper.assertTrue(
                chunk.getBlockEntityNbt(blockPos) != null,
                "Expected a pending block entity tag at " + blockPos);

        for (int attempt = 0; attempt < 512 && runtime.hasSectionHolder(sectionPos); attempt++) {
            runtime.tick();
        }
        helper.assertFalse(
                runtime.hasSectionHolder(sectionPos),
                "Expected the ACCESS lease and holder row to clear before inactive extraction");
        runtime.extractInactiveSections(chunk);

        helper.assertTrue(
                chunk.getBlockEntityNbt(blockPos) == null,
                "Expected dematerialization to move the pending block entity tag into SectionStore");
        helper.assertFalse(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected no live block entity after dematerialization");
        helper.assertFalse(
                chunk.getBlockEntitiesPos().contains(blockPos),
                "Expected no block entity position to remain after dematerialization");
        helper.assertTrue(
                chunk.getSection(index).hasOnlyAir(),
                "Expected dematerialization to replace the live section with an empty shell");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.CHEST),
                "Expected dormant read-through to expose the pending chest block");

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos);
        runtime.tick();

        BlockEntity restored = chunk.getBlockEntity(blockPos);
        if (!(restored instanceof ChestBlockEntity restoredChest)) {
            helper.fail("Expected the pending chest to be restored as a live block entity, got " + restored);
            return;
        }

        ItemStack stack = restoredChest.getItem(0);
        helper.assertTrue(
                stack.is(Items.DIAMOND) && stack.getCount() == 2,
                "Expected 2 diamonds after the pending block entity round trip, got " + stack);

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        releaseTestChunk(level, chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200, batch = "entityRoundTrip")
    public static void entityRoundTripsThroughStore(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_ENTITY_MATERIALIZATION_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 500);
        int chunkX = chunkPos.x;
        int chunkZ = chunkPos.z;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        int sectionY = chunk.getMaxSection() - 14;
        long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        BlockPos spawnPos = new BlockPos(
                chunk.getPos().getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + 8,
                chunk.getPos().getMinBlockZ() + 8);

        helper.assertTrue(
                !runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);

        Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            helper.fail("Expected EntityType.ZOMBIE to create a test zombie");
            return;
        }

        zombie.setPos(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D);
        zombie.setCustomName(Component.literal("maxy-test-zombie"));
        zombie.setPersistenceRequired();
        zombie.setNoAi(true);
        zombie.setNoGravity(true);
        UUID zombieId = zombie.getUUID();

        helper.assertTrue(
                level.addFreshEntity(zombie),
                "Expected the test zombie to be added to the level");
        PersistentEntitySectionManager<Entity> manager = ((ServerLevelAccessor) level).maxy$getEntityManager();
        helper.assertTrue(
                manager.isLoaded(zombieId),
                "Expected the test zombie to be registered in the entity manager");

        UUID playerId = UUID.randomUUID();
        helper.runAfterDelay(10, () -> {
            for (int i = 0; i < 64 && manager.isLoaded(zombieId); i++) {
                runtime.tick();
            }

            helper.assertFalse(
                    manager.isLoaded(zombieId),
                    "Expected the inactive section zombie to be extracted into SectionStore");
            helper.assertTrue(
                    zombie.isRemoved(),
                    "Expected the extracted zombie to use RemovedReason.UNLOADED_TO_CHUNK");
            helper.assertTrue(
                    level.getEntity(zombieId) == null,
                    "Expected the extracted zombie to be absent from the level");

            runtime.updateView(playerId, sectionPos);
            runtime.tick();

            Entity restored = level.getEntity(zombieId);
            if (!(restored instanceof Zombie)) {
                helper.fail("Expected the zombie to be restored from SectionStore, got " + restored);
                return;
            }

            Component restoredName = restored.getCustomName();
            helper.assertTrue(
                    restoredName != null && "maxy-test-zombie".equals(restoredName.getString()),
                    "Expected the restored zombie name to round trip, got " + restoredName);

            restored.discard();
            runtime.removeView(playerId);
            runtime.tick();
            releaseTestChunk(level, chunkPos);
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void contractsMirrorVanilla(GameTestHelper helper) {
        helper.assertTrue(
                SectionLevel.MAX_LEVEL == ChunkLevel.MAX_LEVEL,
                "MAX_LEVEL mismatch: maxy=" + SectionLevel.MAX_LEVEL + ", vanilla=" + ChunkLevel.MAX_LEVEL);
        helper.assertTrue(SectionLevel.FULL_SECTION_LEVEL == 33, "FULL_SECTION_LEVEL must be 33");
        helper.assertTrue(SectionLevel.MAX_LEVEL < 254, "MAX_LEVEL must stay below the 254 sentinel");

        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.FULL_SECTION_LEVEL) == FullChunkStatus.FULL,
                "Vanilla FULL boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.BLOCK_TICKING_LEVEL) == FullChunkStatus.BLOCK_TICKING,
                "Vanilla BLOCK_TICKING boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.ENTITY_TICKING_LEVEL) == FullChunkStatus.ENTITY_TICKING,
                "Vanilla ENTITY_TICKING boundary changed");
        helper.assertTrue(
                ChunkLevel.fullStatus(SectionLevel.FULL_SECTION_LEVEL + 1) == FullChunkStatus.INACCESSIBLE,
                "Vanilla INACCESSIBLE boundary changed");
        helper.assertTrue(ChunkLevel.isLoaded(ChunkLevel.MAX_LEVEL), "Vanilla MAX_LEVEL should be loaded");
        helper.assertTrue(!ChunkLevel.isLoaded(ChunkLevel.MAX_LEVEL + 1), "Vanilla MAX_LEVEL + 1 should not be loaded");

        helper.assertTrue(
                ChunkStatus.getStatusList().size() == SectionStatus.getStatusList().size(),
                "Status count mismatch: vanilla=" + ChunkStatus.getStatusList().size()
                        + ", maxy=" + SectionStatus.getStatusList().size());

        for (ChunkStatus chunkStatus : ChunkStatus.getStatusList()) {
            SectionStatus sectionStatus = SectionStatus.byName(chunkStatus.getName());
            if (sectionStatus == null) {
                helper.fail("No SectionStatus mirrors " + chunkStatus.getName());
                return;
            }

            helper.assertTrue(
                    sectionStatus.getIndex() == chunkStatus.getIndex(),
                    "Index mismatch for " + chunkStatus.getName() + ": maxy=" + sectionStatus.getIndex()
                            + ", vanilla=" + chunkStatus.getIndex());
            helper.assertTrue(
                    sectionStatus.getName().equals(path(chunkStatus.getName())),
                    "Name mismatch: maxy=" + sectionStatus.getName() + ", vanilla=" + chunkStatus.getName());
            helper.assertTrue(
                    SectionLevel.byStatus(sectionStatus) == ChunkLevel.byStatus(chunkStatus),
                    "byStatus mismatch for " + chunkStatus.getName() + ": maxy="
                            + SectionLevel.byStatus(sectionStatus) + ", vanilla=" + ChunkLevel.byStatus(chunkStatus));
        }

        for (int level = 0; level <= SectionLevel.MAX_LEVEL + 2; level++) {
            ChunkStatus vanillaStatus = ChunkLevel.generationStatus(level);
            SectionStatus sectionStatus = SectionLevel.generationStatus(level);
            if (vanillaStatus == null) {
                helper.assertTrue(
                        sectionStatus == SectionStatus.EMPTY,
                        "Expected EMPTY fallback above MAX_LEVEL at level " + level + ", got " + sectionStatus);
            } else {
                helper.assertTrue(
                        sectionStatus.getName().equals(path(vanillaStatus.getName())),
                        "generationStatus mismatch at level " + level + ": maxy=" + sectionStatus.getName()
                                + ", vanilla=" + vanillaStatus.getName());
            }
        }

        for (int level = 0; level <= SectionLevel.MAX_LEVEL + 2; level++) {
            String vanillaFull = ChunkLevel.fullStatus(level).name();
            String sectionFull = SectionLevel.fullStatus(level).name();
            helper.assertTrue(
                    sectionFull.equals(vanillaFull),
                    "fullStatus mismatch at level " + level + ": maxy=" + sectionFull + ", vanilla=" + vanillaFull);
        }

        for (FullChunkStatus vanillaFull : FullChunkStatus.values()) {
            FullSectionStatus sectionFull = FullSectionStatus.valueOf(vanillaFull.name());
            helper.assertTrue(
                    SectionLevel.byStatus(sectionFull) == ChunkLevel.byStatus(vanillaFull),
                    "byStatus(FullStatus) mismatch for " + vanillaFull.name() + ": maxy="
                            + SectionLevel.byStatus(sectionFull) + ", vanilla=" + ChunkLevel.byStatus(vanillaFull));
        }

        int[][] sectionSamples = {
                {0, 0, 0},
                {1, 2, 3},
                {-1, -2, -3},
                {-2097152, -524288, -2097152},
                {2097151, 524287, 2097151},
                {123456, -7890, -654321},
                {-1, 524287, 1}
        };
        for (int[] sample : sectionSamples) {
            int x = sample[0];
            int y = sample[1];
            int z = sample[2];
            long vanillaKey = SectionPos.asLong(x, y, z);
            long sectionKey = SectionPosKey.asLong(x, y, z);

            helper.assertTrue(
                    sectionKey == vanillaKey,
                    "SectionPosKey.asLong mismatch for " + x + "," + y + "," + z + ": maxy=" + sectionKey
                            + ", vanilla=" + vanillaKey);
            helper.assertTrue(
                    SectionPosKey.x(sectionKey) == SectionPos.x(vanillaKey),
                    "SectionPosKey.x mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.y(sectionKey) == SectionPos.y(vanillaKey),
                    "SectionPosKey.y mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.z(sectionKey) == SectionPos.z(vanillaKey),
                    "SectionPosKey.z mismatch for " + x + "," + y + "," + z);
            helper.assertTrue(
                    SectionPosKey.chunkKey(sectionKey) == ChunkPos.asLong(x, z),
                    "SectionPosKey.chunkKey mismatch for " + x + "," + y + "," + z + ": maxy="
                            + SectionPosKey.chunkKey(sectionKey) + ", vanilla=" + ChunkPos.asLong(x, z));
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void columnStoreWrapsVanillaMetadata(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (SectionRuntime.get(level) == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1300);
        long chunkKey = chunkPos.toLong();
        try {
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            ColumnStore store = new ColumnStore(chunk);

            helper.assertTrue(store.getChunk() == chunk, "ColumnStore must wrap the same LevelChunk");
            helper.assertTrue(store.chunkKey() == chunkKey, "ColumnStore chunkKey must match ChunkPos.toLong");
            helper.assertTrue(
                    store.getMinSection() == chunk.getMinSection(),
                    "ColumnStore min section must mirror the chunk");
            helper.assertTrue(
                    store.getMaxSection() == chunk.getMaxSection(),
                    "ColumnStore max section must mirror the chunk");
            helper.assertTrue(
                    store.getSectionsCount() == chunk.getSectionsCount(),
                    "ColumnStore section count must mirror the chunk");

            Heightmap vanillaHeightmap = null;
            for (Map.Entry<Heightmap.Types, Heightmap> entry : chunk.getHeightmaps()) {
                if (entry.getKey() == Heightmap.Types.WORLD_SURFACE) {
                    vanillaHeightmap = entry.getValue();
                    break;
                }
            }
            helper.assertTrue(
                    store.getHeightmap(Heightmap.Types.WORLD_SURFACE) == vanillaHeightmap,
                    "ColumnStore must return the vanilla WORLD_SURFACE heightmap instance");
            if (vanillaHeightmap != null) {
                helper.assertTrue(
                        store.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8)
                                == chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8),
                        "ColumnStore getHeight must mirror the chunk heightmap");
            }

            helper.assertTrue(
                    store.getStructureStarts().size() == chunk.getAllStarts().size(),
                    "ColumnStore structure starts must mirror the chunk");
            helper.assertTrue(
                    store.getStructureReferences().size() == chunk.getAllReferences().size(),
                    "ColumnStore structure references must mirror the chunk");

            int sectionY = level.getMinSection();
            LevelChunkSection section = store.getSection(sectionY);
            helper.assertTrue(section != null, "ColumnStore must expose the bottom section");
            helper.assertTrue(
                    store.getBiomes(sectionY) != null,
                    "ColumnStore must expose biomes for the bottom section");
            helper.assertTrue(
                    store.getSection(sectionY - 1) == null,
                    "ColumnStore must reject sections below the level height");
            helper.assertTrue(
                    store.getBiomeAt(
                            chunk.getPos().getMinBlockX() + 8,
                            level.getMinBuildHeight() + 8,
                            chunk.getPos().getMinBlockZ() + 8) != null,
                    "ColumnStore must expose a biome at a block position");
            helper.assertTrue(
                    store.hasAttachments() == chunk.hasAttachments(),
                    "ColumnStore attachment presence must mirror the chunk");
            helper.assertTrue(
                    store.getAttachmentHolder() == chunk.getAttachmentHolder(),
                    "ColumnStore must expose the chunk attachment holder");
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void benchmarkSummaryReportsRuntimeCounters(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        String summary = MaxYSelfTest.benchmarkSummary(level);
        helper.assertTrue(
                summary.contains("sectionsCount=" + level.getSectionsCount()),
                "Benchmark summary must report sectionsCount: " + summary);
        helper.assertTrue(
                summary.contains("baseline1024="),
                "Benchmark summary must report the 1024 baseline flag: " + summary);
        helper.assertTrue(
                summary.contains("maxPerColumn="),
                "Benchmark summary must report maxPerColumn: " + summary);
        helper.assertTrue(
                summary.contains("lastTickNanos="),
                "Benchmark summary must report lastTickNanos: " + summary);
        helper.assertTrue(
                summary.contains("randomTickCalls=") && summary.contains("randomTickSections="),
                "Benchmark summary must report random tick counts: " + summary);
        helper.assertTrue(
                summary.contains("columnsAtCapacity="),
                "Benchmark summary must report column capacity state: " + summary);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void saveAndPersistCommandsAreRegistered(GameTestHelper helper) {
        CommandDispatcher<CommandSourceStack> dispatcher =
                helper.getLevel().getServer().getCommands().getDispatcher();
        CommandNode<CommandSourceStack> maxy = dispatcher.getRoot().getChild("maxy");
        helper.assertTrue(maxy != null, "Expected /maxy to be registered");
        if (maxy == null) {
            return;
        }

        CommandNode<CommandSourceStack> save = maxy.getChild("save");
        helper.assertTrue(
                save != null && save.getCommand() != null,
                "Expected an executable /maxy save command");
        CommandNode<CommandSourceStack> persist = maxy.getChild("persisttest");
        helper.assertTrue(persist != null, "Expected /maxy persisttest to be registered");
        if (persist != null) {
            for (String subcommand : List.of("setup", "check", "clear")) {
                CommandNode<CommandSourceStack> child = persist.getChild(subcommand);
                helper.assertTrue(
                        child != null && child.getCommand() != null,
                        "Expected an executable /maxy persisttest " + subcommand + " command");
            }
        }

        CommandSourceStack level2 = helper.getLevel()
                .getServer()
                .createCommandSourceStack()
                .withPermission(2);
        helper.assertTrue(
                maxy.getRequirement().test(level2),
                "Expected /maxy to allow permission level 2");
        helper.assertFalse(
                maxy.getRequirement().test(level2.withPermission(1)),
                "Expected /maxy to reject permission level 1");

        helper.assertTrue(
                MaxYPersistTest.DIAMONDS == 3,
                "Persist scene must place exactly 3 diamonds in the chest");
        helper.assertTrue(
                "maxy-persist-zombie".equals(MaxYPersistTest.ZOMBIE_NAME),
                "Persist zombie name must stay stable across restarts");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void loadTestCommandIsRegistered(GameTestHelper helper) {
        CommandDispatcher<CommandSourceStack> dispatcher =
                helper.getLevel().getServer().getCommands().getDispatcher();
        CommandNode<CommandSourceStack> maxy = dispatcher.getRoot().getChild("maxy");
        helper.assertTrue(maxy != null, "Expected /maxy to be registered");
        if (maxy == null) {
            return;
        }

        CommandNode<CommandSourceStack> loadtest = maxy.getChild("loadtest");
        helper.assertTrue(
                loadtest != null && loadtest.getCommand() != null,
                "Expected an executable /maxy loadtest command");
        if (loadtest == null) {
            return;
        }

        CommandNode<CommandSourceStack> count = loadtest.getChild("count");
        helper.assertTrue(
                count != null && count.getCommand() != null,
                "Expected an executable /maxy loadtest count argument");

        CommandSourceStack level2 = helper.getLevel()
                .getServer()
                .createCommandSourceStack()
                .withPermission(2);
        helper.assertTrue(
                maxy.getRequirement().test(level2),
                "Expected /maxy loadtest to allow permission level 2");
        helper.assertFalse(
                maxy.getRequirement().test(level2.withPermission(1)),
                "Expected /maxy loadtest to reject permission level 1");
        helper.succeed();
    }

    private static void awaitNoTickets(SectionRuntime runtime, long sectionPos) {
        for (int attempt = 0; attempt < SectionTicketType.ACCESS.timeout() + 5 && runtime.getTicketCount(sectionPos) > 0; attempt++) {
            runtime.tick();
        }
        runtime.tick();
    }

    private static void awaitSectionUnloaded(SectionRuntime runtime, long sectionPos) {
        for (int attempt = 0; attempt < 512 && runtime.hasSectionHolder(sectionPos); attempt++) {
            runtime.tick();
        }
    }

    private static void assertBlockTickingSections(
            GameTestHelper helper,
            SectionRuntime runtime,
            LevelChunk chunk,
            LevelChunkSection[] sections) {
        int chunkX = chunk.getPos().x;
        int chunkZ = chunk.getPos().z;
        for (int index = 0; index < sections.length; index++) {
            int sectionY = runtime.getRandomTickSectionY(index);
            long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
            SectionHolder holder = runtime.getSectionHolder(sectionPos);
            helper.assertTrue(
                    holder != null && holder.isFullStatusAtLeast(FullSectionStatus.BLOCK_TICKING),
                    "Random tick section " + sectionY + " must come from a block-ticking holder row");
            helper.assertTrue(
                    runtime.isSectionLoaded(sectionPos),
                    "Random tick section " + sectionY + " must be materialized, not an empty shell");
            int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
            helper.assertTrue(
                    sectionIndex >= 0 && sections[index] == chunk.getSection(sectionIndex),
                    "Random ticks must use the live LevelChunkSection at " + sectionY);
        }
    }

    private static void assertActiveSectionsWithinHeight(
            GameTestHelper helper, SectionRuntime runtime, ServerLevel level) {
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        for (long sectionPos : runtime.getActiveSections()) {
            int sectionY = SectionPosKey.y(sectionPos);
            helper.assertTrue(
                    sectionY >= minSection && sectionY < maxSection,
                    "Active section Y " + sectionY + " is outside [" + minSection + ", " + maxSection + ")");
        }
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, BlockPos origin, int chunkOffset) {
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + chunkOffset,
                SectionPos.blockToSectionCoord(origin.getZ()) + chunkOffset);
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
        return chunkPos;
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
    }

    private static String path(String resourceName) {
        int colon = resourceName.indexOf(':');
        return colon >= 0 ? resourceName.substring(colon + 1) : resourceName;
    }
}
