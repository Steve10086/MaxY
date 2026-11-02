package com.maxy.gametest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ServerLevelAccessor;
import com.maxy.network.SectionUpdatePayload;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionLevel;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionStatus;
import com.maxy.section.store.ColumnStore;
import com.maxy.selftest.MaxYPersistTest;
import com.maxy.selftest.MaxYSelfTest;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;

import io.netty.buffer.Unpooled;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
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
import net.minecraft.world.level.biome.Biome;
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

        int radiusXZ = level.getServer().getPlayerList().getViewDistance();
        int radiusY = Math.min(radiusXZ, SectionRuntime.maxVerticalRadius(level.getSectionsCount()));
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 200;
        int centerY = 4;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 200;
        long center = SectionPos.asLong(centerX, centerY, centerZ);
        UUID playerId = UUID.randomUUID();

        runtime.updateView(playerId, center);
        runtime.tick();
        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                int sectionY = centerY + dy;
                if (sectionY < minSection || sectionY >= maxSection) {
                    continue;
                }
                for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                    long sectionPos = SectionPos.asLong(centerX + dx, sectionY, centerZ + dz);
                    helper.assertTrue(
                            runtime.isActive(sectionPos),
                            "Expected " + sectionPos + " to be active after updateView");
                }
            }
        }
        helper.assertTrue(
                runtime.snapshot().holders() > 0,
                "Expected holders to be created for active sections");
        helper.assertTrue(
                runtime.getLoadProof().maxActiveSectionsPerColumn() < level.getSectionsCount(),
                "Expected no column to be fully active under a single view");

        runtime.removeView(playerId);
        runtime.tick();
        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                int sectionY = centerY + dy;
                if (sectionY < minSection || sectionY >= maxSection) {
                    continue;
                }
                for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                    long sectionPos = SectionPos.asLong(centerX + dx, sectionY, centerZ + dz);
                    helper.assertFalse(
                            runtime.isActive(sectionPos),
                            "Expected " + sectionPos + " to be inactive after removeView");
                }
            }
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
                    activeInColumn < level.getSectionsCount(),
                    "Forced chunk column must not be fully active, got " + activeInColumn
                            + " of " + level.getSectionsCount());
            helper.assertTrue(
                    runtime.getLoadProof().maxActiveSectionsPerColumn() < level.getSectionsCount(),
                    "Expected no column to be fully active after a forced chunk view");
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
    public static void noColumnFullyActiveUnderManyViews(GameTestHelper helper) {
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
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection();
        List<UUID> viewIds = new ArrayList<>();

        try {
            for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
                UUID viewId = UUID.randomUUID();
                viewIds.add(viewId);
                runtime.updateView(viewId, SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z));
            }

            runtime.tick();
            SectionRuntime.LoadProof proof = runtime.getLoadProof();
            helper.assertTrue(
                    proof.maxActiveSectionsPerColumn() < level.getSectionsCount(),
                    "Expected maxPerColumn < sectionsCount, got " + proof.maxActiveSectionsPerColumn()
                            + "/" + level.getSectionsCount());
            helper.assertTrue(
                    proof.columnGuardHits() > 0,
                    "Expected the column guard to reject sections beyond sectionsCount - 1, got "
                            + proof.columnGuardHits() + " guard hits");

            Map<Long, Integer> activePerColumn = new HashMap<>();
            for (long sectionPos : runtime.getActiveSections()) {
                activePerColumn.merge(SectionPosKey.chunkKey(sectionPos), 1, Integer::sum);
            }
            for (Map.Entry<Long, Integer> entry : activePerColumn.entrySet()) {
                long chunkKey = entry.getKey();
                int active = entry.getValue();
                helper.assertTrue(
                        active < level.getSectionsCount(),
                        "Column (" + ChunkPos.getX(chunkKey) + ", " + ChunkPos.getZ(chunkKey)
                                + ") has " + active + " active sections, sectionsCount is "
                                + level.getSectionsCount());
            }
            helper.assertTrue(
                    activePerColumn.getOrDefault(chunkPos.toLong(), 0) > 0,
                    "Expected the test column to have active sections");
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
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 1100;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 1100;
        long bottomCenter = SectionPos.asLong(chunkX, bottomCenterY, chunkZ);
        long topCenter = SectionPos.asLong(chunkX, topCenterY, chunkZ);
        UUID viewId = UUID.randomUUID();

        try {
            runtime.updateView(viewId, bottomCenter);
            runtime.tick();
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(chunkX, bottomCenterY, chunkZ)),
                    "Expected the bottom view center to be active before moving");
            long guardHitsBefore = runtime.getLoadProof().columnGuardHits();

            runtime.updateView(viewId, topCenter);
            runtime.tick();

            SectionRuntime.LoadProof proof = runtime.getLoadProof();
            helper.assertTrue(
                    proof.maxActiveSectionsPerColumn() < sectionsCount,
                    "Expected maxPerColumn < sectionsCount after moving the view, got "
                            + proof.maxActiveSectionsPerColumn() + "/" + sectionsCount);
            helper.assertTrue(
                    proof.columnGuardHits() == guardHitsBefore,
                    "Moving the view should remove old sections before adding new ones, but guard hits rose from "
                            + guardHitsBefore + " to " + proof.columnGuardHits());

            int expectedMin = Math.max(minSection, topCenterY - verticalRadius);
            int expectedMax = Math.min(maxSection - 1, topCenterY + verticalRadius);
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
                    activeInColumn == expectedMax - expectedMin + 1,
                    "Expected " + (expectedMax - expectedMin + 1) + " active sections after moving the view, got "
                            + activeInColumn);
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(chunkX, topCenterY, chunkZ)),
                    "Expected the new top view center to stay active");
        } finally {
            runtime.removeView(viewId);
            runtime.tick();
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void pendingSectionsRecoverAfterViewRemoval(GameTestHelper helper) {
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
        int bottomCenterY = Math.min(maxSection - 1, minSection + verticalRadius);
        int topCenterY = maxSection - 1;
        if (verticalRadius <= 0 || bottomCenterY >= topCenterY) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int chunkX = SectionPos.blockToSectionCoord(origin.getX()) + 1200;
        int chunkZ = SectionPos.blockToSectionCoord(origin.getZ()) + 1200;
        long topCenter = SectionPos.asLong(chunkX, topCenterY, chunkZ);
        UUID bottomViewId = UUID.randomUUID();
        UUID topViewId = UUID.randomUUID();

        try {
            long guardHitsBefore = runtime.getLoadProof().columnGuardHits();
            runtime.updateView(bottomViewId, SectionPos.asLong(chunkX, bottomCenterY, chunkZ));
            runtime.updateView(topViewId, topCenter);
            runtime.tick();

            SectionRuntime.LoadProof cappedProof = runtime.getLoadProof();
            helper.assertTrue(
                    cappedProof.maxActiveSectionsPerColumn() < sectionsCount,
                    "Expected maxPerColumn < sectionsCount while two views compete, got "
                            + cappedProof.maxActiveSectionsPerColumn() + "/" + sectionsCount);
            helper.assertTrue(
                    cappedProof.columnGuardHits() > guardHitsBefore,
                    "Expected the column guard to defer at least one section");
            helper.assertFalse(
                    runtime.isActive(topCenter),
                    "Expected the top view center to be deferred while the bottom view still occupies the column");

            long guardHitsAfterCapping = cappedProof.columnGuardHits();
            runtime.removeView(bottomViewId);
            runtime.tick();
            runtime.tick();

            int expectedMin = Math.max(minSection, topCenterY - verticalRadius);
            int expectedMax = Math.min(maxSection - 1, topCenterY + verticalRadius);
            int activeInColumn = 0;
            for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
                long sectionPos = SectionPos.asLong(chunkX, sectionY, chunkZ);
                if (sectionY >= expectedMin && sectionY <= expectedMax) {
                    helper.assertTrue(
                            runtime.isActive(sectionPos),
                            "Expected deferred section " + sectionY + " to recover after the other view left");
                    activeInColumn++;
                }
            }

            SectionRuntime.LoadProof recoveredProof = runtime.getLoadProof();
            helper.assertTrue(
                    runtime.isActive(topCenter),
                    "Expected the top view center to recover after the other view left");
            helper.assertTrue(
                    activeInColumn == expectedMax - expectedMin + 1,
                    "Expected " + (expectedMax - expectedMin + 1) + " active sections after recovery, got "
                            + activeInColumn);
            helper.assertTrue(
                    recoveredProof.maxActiveSectionsPerColumn() < sectionsCount,
                    "Expected maxPerColumn < sectionsCount after recovery, got "
                            + recoveredProof.maxActiveSectionsPerColumn() + "/" + sectionsCount);
            helper.assertTrue(
                    recoveredProof.columnGuardHits() == guardHitsAfterCapping,
                    "Recovery should reuse freed capacity without new guard hits, got "
                            + guardHitsAfterCapping + " -> " + recoveredProof.columnGuardHits());
        } finally {
            runtime.removeView(topViewId);
            runtime.removeView(bottomViewId);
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
        int sectionX = SectionPos.blockToSectionCoord(origin.getX()) + 600;
        int sectionZ = SectionPos.blockToSectionCoord(origin.getZ()) + 600;
        UUID playerId = UUID.randomUUID();

        try {
            runtime.updateView(playerId, SectionPos.asLong(sectionX, maxSection + 10, sectionZ));
            runtime.tick();
            assertActiveSectionsWithinHeight(helper, runtime, level);
            helper.assertFalse(
                    runtime.isActive(SectionPos.asLong(sectionX, maxSection, sectionZ)),
                    "Expected section above the level height to stay inactive");
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(sectionX, maxSection - 1, sectionZ)),
                    "Expected the clamped top section to be active");

            runtime.updateView(playerId, SectionPos.asLong(sectionX, minSection - 10, sectionZ));
            runtime.tick();
            assertActiveSectionsWithinHeight(helper, runtime, level);
            helper.assertFalse(
                    runtime.isActive(SectionPos.asLong(sectionX, minSection - 1, sectionZ)),
                    "Expected section below the level height to stay inactive");
            helper.assertTrue(
                    runtime.isActive(SectionPos.asLong(sectionX, minSection, sectionZ)),
                    "Expected the clamped bottom section to be active");
        } finally {
            runtime.removeView(playerId);
            runtime.tick();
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
        runtime.updateView(playerId, sectionPos);
        runtime.tick();

        LevelChunkSection active = chunk.getSection(index);
        helper.assertTrue(
                active != null && !active.hasOnlyAir(),
                "Expected the active section to be materialized");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Materialized section lost the placed stone");

        runtime.removeView(playerId);
        runtime.tick();

        LevelChunkSection dormant = chunk.getSection(index);
        helper.assertTrue(
                dormant != null && dormant.hasOnlyAir(),
                "Expected the inactive section to be dematerialized into SectionStore");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected dormant read-through to expose the stored stone");

        BlockPos dirtPos = blockPos.offset(2, 0, 0);
        level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
        helper.assertTrue(
                level.getBlockState(dirtPos).is(Blocks.DIRT),
                "Expected dirt written into the dormant section shell");

        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected SectionStore to restore the placed stone");
        helper.assertTrue(
                level.getBlockState(dirtPos).is(Blocks.DIRT),
                "Expected dirt written into the dormant shell to survive materialization");

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(dirtPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.removeView(playerId);
        runtime.tick();
        releaseTestChunk(level, chunkPos);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void getSectionsCompatMaterializesColumn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()
                || !Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 600);
        long chunkKey = chunkPos.toLong();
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

        helper.assertFalse(
                runtime.isActive(sectionPos),
                "Test section should start inactive: " + sectionPos);
        helper.assertFalse(
                runtime.isCompatColumn(chunkKey),
                "Test chunk should not start in compatibility mode");

        level.setBlock(blockPos, Blocks.STONE.defaultBlockState(), 3);

        UUID playerId = UUID.randomUUID();
        runtime.updateView(playerId, sectionPos);
        runtime.tick();
        runtime.removeView(playerId);
        runtime.tick();

        LevelChunkSection dormant = chunk.getSection(index);
        helper.assertTrue(
                dormant != null && dormant.hasOnlyAir(),
                "Expected the test section to be dematerialized before getSections()");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected dormant read-through to expose the stored stone");
        helper.assertFalse(
                runtime.isCompatColumn(chunkKey),
                "Dematerializing the inactive section should not enter compatibility mode");

        LevelChunkSection[] sections = chunk.getSections();

        helper.assertTrue(
                runtime.isCompatColumn(chunkKey),
                "Expected getSections() to put the column into compatibility mode");
        helper.assertTrue(
                sections.length == chunk.getSectionsCount(),
                "Expected the compatibility array to cover the full column, got " + sections.length
                        + " of " + chunk.getSectionsCount());
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            helper.assertTrue(
                    sections[sectionIndex] != null,
                    "Expected compatibility section " + sectionIndex + " to be materialized");
        }
        helper.assertTrue(
                !chunk.getSection(index).hasOnlyAir(),
                "Expected compatibility mode to materialize the dormant section");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected compatibility mode to restore the stone from SectionStore");

        runtime.tick();
        runtime.extractInactiveSections(chunk);

        helper.assertTrue(
                runtime.isCompatColumn(chunkKey),
                "Expected the column to stay in compatibility mode after tick()");
        helper.assertTrue(
                level.getBlockState(blockPos).is(Blocks.STONE),
                "Expected the compatibility column to survive extractInactiveSections()");
        helper.assertTrue(
                !chunk.getSection(index).hasOnlyAir(),
                "Expected the compatibility section to stay materialized after tick()");

        level.setBlock(blockPos, Blocks.AIR.defaultBlockState(), 3);
        runtime.exitCompatMode(chunkKey);
        runtime.extractInactiveSections(chunk);
        helper.assertFalse(
                runtime.isCompatColumn(chunkKey),
                "Expected exitCompatMode to leave compatibility mode");
        releaseTestChunk(level, chunkPos);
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

        runtime.removeView(playerId);
        runtime.tick();
        helper.assertFalse(
                chunk.getBlockEntities().containsKey(blockPos),
                "Expected the chest to be moved out of the chunk when the section becomes inactive");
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

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void chunkLoadDoesNotEnterCompatMode(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()
                || !Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int compatBefore = runtime.snapshot().compatColumns();
        ChunkPos chunkPos = reserveTestChunk(level, origin, 700);
        long chunkKey = chunkPos.toLong();

        try {
            helper.assertFalse(
                    runtime.isCompatColumn(chunkKey),
                    "Loading chunk " + chunkPos + " must not enter compatibility mode");
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            int highestFilled = chunk.getHighestFilledSectionIndex();
            helper.assertTrue(
                    highestFilled >= -1 && highestFilled < chunk.getSectionsCount(),
                    "Unexpected highest filled section index " + highestFilled);
            runtime.tick();

            helper.assertFalse(
                    runtime.isCompatColumn(chunkKey),
                    "Chunk " + chunkPos + " entered compatibility mode during load or tick");
            helper.assertTrue(
                    runtime.snapshot().compatColumns() == compatBefore,
                    "compatColumns changed from " + compatBefore + " to "
                            + runtime.snapshot().compatColumns() + " while loading " + chunkPos);
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void chunkPacketDoesNotEnterCompatMode(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()
                || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()
                || !Config.SECTION_GET_SECTIONS_COMPAT_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int compatBefore = runtime.snapshot().compatColumns();
        ChunkPos chunkPos = reserveTestChunk(level, origin, 900);
        long chunkKey = chunkPos.toLong();

        try {
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            helper.assertFalse(
                    runtime.isCompatColumn(chunkKey),
                    "Chunk " + chunkPos + " entered compatibility mode before packet construction");

            new ClientboundLevelChunkPacketData(chunk);

            helper.assertFalse(
                    runtime.isCompatColumn(chunkKey),
                    "Constructing a chunk packet must not enter compatibility mode for " + chunkPos);
            helper.assertTrue(
                    runtime.snapshot().compatColumns() == compatBefore,
                    "compatColumns changed from " + compatBefore + " to "
                            + runtime.snapshot().compatColumns() + " while building a chunk packet for " + chunkPos);
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void sectionUpdatePayloadRoundTrips(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        LevelChunkSection section = new LevelChunkSection(biomes);
        section.setBlockState(1, 2, 3, Blocks.STONE.defaultBlockState());
        section.setBlockState(4, 5, 6, Blocks.DIRT.defaultBlockState());

        byte[] sectionData = SectionUpdatePayload.encodeSection(section);
        helper.assertTrue(sectionData.length > 0, "Expected a non-empty encoded section");

        LevelChunkSection decoded = SectionUpdatePayload.decodeSection(sectionData, biomes);
        helper.assertFalse(decoded.hasOnlyAir(), "Expected the decoded section to contain blocks");
        helper.assertTrue(
                decoded.getBlockState(1, 2, 3).is(Blocks.STONE),
                "Expected stone at 1,2,3 after the section round trip, got " + decoded.getBlockState(1, 2, 3));
        helper.assertTrue(
                decoded.getBlockState(4, 5, 6).is(Blocks.DIRT),
                "Expected dirt at 4,5,6 after the section round trip, got " + decoded.getBlockState(4, 5, 6));
        helper.assertTrue(
                decoded.getBlockState(0, 0, 0).isAir(),
                "Expected air at 0,0,0 after the section round trip");

        CompoundTag blockEntityTag = new CompoundTag();
        blockEntityTag.putString("id", "minecraft:chest");
        blockEntityTag.putInt("x", 3);
        blockEntityTag.putInt("y", 4);
        blockEntityTag.putInt("z", 5);
        long sectionPos = SectionPos.asLong(0, 0, 0);
        SectionUpdatePayload payload =
                new SectionUpdatePayload(sectionPos, sectionData, List.of(blockEntityTag));

        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        SectionUpdatePayload.STREAM_CODEC.encode(buffer, payload);
        SectionUpdatePayload roundTripped = SectionUpdatePayload.STREAM_CODEC.decode(buffer);

        helper.assertTrue(
                roundTripped.sectionPos() == sectionPos,
                "Expected section pos " + sectionPos + ", got " + roundTripped.sectionPos());
        helper.assertTrue(
                Arrays.equals(roundTripped.sectionData(), sectionData),
                "Expected section bytes to round trip");
        helper.assertTrue(
                roundTripped.blockEntities().size() == 1,
                "Expected one block entity after the payload round trip, got " + roundTripped.blockEntities().size());
        helper.assertTrue(
                "minecraft:chest".equals(roundTripped.blockEntities().get(0).getString("id")),
                "Expected the chest id to round trip");

        SectionUpdatePayload emptyPayload = new SectionUpdatePayload(sectionPos, new byte[0], List.of());
        FriendlyByteBuf emptyBuffer = new FriendlyByteBuf(Unpooled.buffer());
        SectionUpdatePayload.STREAM_CODEC.encode(emptyBuffer, emptyPayload);
        SectionUpdatePayload emptyRoundTrip = SectionUpdatePayload.STREAM_CODEC.decode(emptyBuffer);
        helper.assertTrue(emptyRoundTrip.sectionData().length == 0, "Expected empty section data to round trip");
        helper.assertTrue(emptyRoundTrip.blockEntities().isEmpty(), "Expected no block entities to round trip");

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
        helper.assertFalse(
                runtime.isCompatColumn(chunkPos.toLong()),
                "Test chunk should not start in compatibility mode");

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

    @GameTest(template = "empty", timeoutTicks = 200)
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
    public static void columnStoreWrapsVanillaMetadataWithoutCompat(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 1300);
        long chunkKey = chunkPos.toLong();
        int compatBefore = runtime.snapshot().compatColumns();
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

            helper.assertFalse(
                    runtime.isCompatColumn(chunkKey),
                    "Reading ColumnStore metadata must not enter compatibility mode");
            helper.assertTrue(
                    runtime.snapshot().compatColumns() == compatBefore,
                    "compatColumns changed while reading ColumnStore metadata");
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
                summary.contains("compatColumns=") && summary.contains("guardHits="),
                "Benchmark summary must report compatColumns and guardHits: " + summary);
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
