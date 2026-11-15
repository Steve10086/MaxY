package com.maxy.gametest;

import java.lang.reflect.Field;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.debug.SectionNetworkProbe;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionSkyLightSources;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionNetworkQueueGameTests {
    private SectionNetworkQueueGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "networkQueue")
    public static void fullChunkPacketDoesNotDropPendingMaterialization(GameTestHelper helper) {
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

        ChunkPos chunkPos = reserveTestChunk(level, helper, 900);
        LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
        int sectionY = chunk.getMaxSection() - 12;
        long sectionPos = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
        BlockPos block = blockPos(chunkPos, sectionY, 8);
        UUID view = UUID.randomUUID();

        AtomicReference<SectionNetworkProbe.Capture> captureRef = new AtomicReference<>();
        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            level.setBlock(block, Blocks.STONE.defaultBlockState(), 3);
            runtime.updateView(view, sectionPos, 0);
            runtime.tick();
            helper.assertTrue(runtime.isSectionLoaded(sectionPos), "Expected the section to materialize");

            runtime.dematerializeSection(sectionPos);
            helper.assertFalse(runtime.isSectionLoaded(sectionPos), "Expected the section to dematerialize");

            SectionNetworkProbe.reset();
            SectionNetworkProbe.enabled = true;
            runtime.materializeSection(sectionPos);
            helper.assertTrue(runtime.isSectionLoaded(sectionPos), "Expected the section to materialize again");
        });
        sequence.thenWaitUntil(() -> {
            SectionNetworkProbe.Capture capture = SectionNetworkProbe.captures().stream()
                    .filter(entry -> entry.chunkKey() == chunkPos.toLong())
                    .findFirst()
                    .orElse(null);
            captureRef.set(capture);
            helper.assertTrue(
                    capture != null,
                    "Waiting for a network update for the test chunk; pendingNetwork="
                            + runtime.pendingSectionNetworkCount()
                            + " pendingSection=" + runtime.hasPendingSectionNetwork(sectionPos)
                            + " pendingSkyLight=" + pendingSkyLightChunks(runtime).contains(chunkPos.toLong()));
        });
        sequence.thenExecute(() -> {
            try {
                SectionNetworkProbe.Capture capture = captureRef.get();
                helper.assertTrue(
                        capture != null,
                        "Expected a network update for the test chunk");
                helper.assertTrue(
                        capture.changedSections().contains(sectionPos),
                        "Full-chunk update dropped the materialized section; changed="
                                + capture.changedSections() + " expected=" + sectionPos);
            } finally {
                SectionNetworkProbe.enabled = false;
                runtime.removeView(view);
                runtime.tick();
                level.setBlock(block, Blocks.AIR.defaultBlockState(), 3);
                releaseTestChunk(level, chunkPos);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400, batch = "networkQueue")
    public static void networkFlushDoesNotRunWithPendingSkyLightChunks(GameTestHelper helper) {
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

        ChunkPos[] chunks = new ChunkPos[] {
                reserveTestChunk(level, helper, 920),
                reserveTestChunk(level, helper, 921),
                reserveTestChunk(level, helper, 922)
        };
        UUID[] views = new UUID[chunks.length];
        long[] sectionPositions = new long[chunks.length];
        int[] sectionYs = new int[chunks.length];
        BlockPos[] blocks = new BlockPos[chunks.length];

        try {
            for (int index = 0; index < chunks.length; index++) {
                ChunkPos chunkPos = chunks[index];
                LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
                int sectionY = chunk.getMaxSection() - 8;
                sectionYs[index] = sectionY;
                sectionPositions[index] = SectionPos.asLong(chunkPos.x, sectionY, chunkPos.z);
                blocks[index] = blockPos(chunkPos, sectionY, 8);
                fillRoof(level, chunkPos, sectionY);
                views[index] = UUID.randomUUID();
                runtime.updateView(views[index], sectionPositions[index], 0);
            }

            SectionNetworkProbe.reset();
            SectionNetworkProbe.enabled = true;
            Set<Long> targetChunks = new java.util.HashSet<>();
            for (ChunkPos chunkPos : chunks) {
                targetChunks.add(chunkPos.toLong());
            }

            List<SectionNetworkProbe.Capture> captures = List.of();
            boolean capturedTarget = false;
            for (int attempt = 0; attempt < 80 && !capturedTarget; attempt++) {
                runtime.tick();
                captures = SectionNetworkProbe.captures();
                for (SectionNetworkProbe.Capture capture : captures) {
                    if (targetChunks.contains(capture.chunkKey())) {
                        capturedTarget = true;
                        break;
                    }
                }
            }

            for (int index = 0; index < sectionPositions.length; index++) {
                helper.assertTrue(
                        runtime.isSectionLoaded(sectionPositions[index]),
                        "Expected proof chunk section " + index + " to materialize");
            }

            helper.assertTrue(capturedTarget, "Expected a network update for at least one proof chunk");

            Set<Long> pendingSkyLight = pendingSkyLightChunks(runtime);
            Set<Long> pendingTarget = new java.util.HashSet<>(pendingSkyLight);
            pendingTarget.retainAll(targetChunks);
            for (SectionNetworkProbe.Capture capture : captures) {
                helper.assertFalse(
                        pendingTarget.contains(capture.chunkKey()),
                        "Network packet built while target sky-light chunk was still pending: "
                                + capture.chunkKey() + " pendingTarget=" + pendingTarget);
            }

            int minLightSection = level.getLightEngine().getMinLightSection();
            for (int index = 0; index < chunks.length; index++) {
                LevelChunk chunk = level.getChunk(chunks[index].x, chunks[index].z);
                ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(
                        chunk,
                        level.getLightEngine(),
                        null,
                        null);
                int lightIndex = sectionYs[index] - minLightSection;
                BitSet skyMask = packet.getLightData().getSkyYMask();
                BitSet emptySkyMask = packet.getLightData().getEmptySkyYMask();
                helper.assertTrue(
                        lightIndex >= 0 && lightIndex < level.getLightEngine().getLightSectionCount(),
                        "Proof section is outside the light section range: " + sectionYs[index]);
                boolean hasSkyLayer = level.getLightEngine()
                        .getLayerListener(LightLayer.SKY)
                        .getDataLayerData(SectionPos.of(chunks[index], sectionYs[index])) != null;
                helper.assertTrue(
                        skyMask.get(lightIndex) || emptySkyMask.get(lightIndex),
                        "Proof chunk " + index + " has no sky-light data at light index " + lightIndex
                                + " sectionEmpty=" + chunk.getSection(chunk.getSectionIndexFromSectionY(sectionYs[index])).hasOnlyAir()
                                + " skyLayer=" + hasSkyLayer
                                + " pending=" + pendingTarget);
                helper.assertTrue(
                        ((SectionSkyLightSources) ((ChunkAccessAccessor) chunk).maxy$getSkyLightSources())
                                .getLowestSourceY(8, 8) == blocks[index].getY() + 1,
                        "Proof chunk " + index + " did not keep its roof as the column source");
            }
        } finally {
            SectionNetworkProbe.enabled = false;
            for (int index = 0; index < chunks.length; index++) {
                runtime.removeView(views[index]);
                clearRoof(level, chunks[index], sectionYs[index]);
                releaseTestChunk(level, chunks[index]);
            }
            runtime.tick();
        }

        helper.succeed();
    }

    @SuppressWarnings("unchecked")
    private static Set<Long> pendingSkyLightChunks(SectionRuntime runtime) {
        try {
            Field field = SectionRuntime.class.getDeclaredField("pendingSkyLightChunks");
            field.setAccessible(true);
            return Set.copyOf((Set<Long>) field.get(runtime));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to inspect pending sky-light chunks", exception);
        }
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, GameTestHelper helper, int chunkOffset) {
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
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

    private static BlockPos blockPos(ChunkPos chunkPos, int sectionY, int localY) {
        return new BlockPos(
                chunkPos.getMinBlockX() + 8,
                SectionPos.sectionToBlockCoord(sectionY) + localY,
                chunkPos.getMinBlockZ() + 8);
    }

    private static void fillRoof(ServerLevel level, ChunkPos chunkPos, int sectionY) {
        int y = SectionPos.sectionToBlockCoord(sectionY) + 8;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                level.setBlock(
                        new BlockPos(chunkPos.getMinBlockX() + x, y, chunkPos.getMinBlockZ() + z),
                        Blocks.STONE.defaultBlockState(),
                        3);
            }
        }
    }

    private static void clearRoof(ServerLevel level, ChunkPos chunkPos, int sectionY) {
        int y = SectionPos.sectionToBlockCoord(sectionY) + 8;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                level.setBlock(
                        new BlockPos(chunkPos.getMinBlockX() + x, y, chunkPos.getMinBlockZ() + z),
                        Blocks.AIR.defaultBlockState(),
                        3);
            }
        }
    }
}
