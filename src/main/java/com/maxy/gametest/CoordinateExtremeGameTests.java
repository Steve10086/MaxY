package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.world.CoordinateLimits;

import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * A1 acceptance at the horizontal extremes: lighting, fluids, block ticks, POI and the network's block positions work
 * in a column next to +-{@link CoordinateLimits#LIMIT} on X and Z. (The vertical extreme needs a dimension that tall;
 * until then the packed Y field is covered by CoordinateLimitGameTests.)
 */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class CoordinateExtremeGameTests {
    private CoordinateExtremeGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void worldFeaturesWorkNextToPlusLimit(GameTestHelper helper) {
        run(helper, CoordinateLimits.LIMIT - 64, CoordinateLimits.LIMIT - 64);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void worldFeaturesWorkNextToMinusLimit(GameTestHelper helper) {
        run(helper, -CoordinateLimits.LIMIT + 32, -CoordinateLimits.LIMIT + 32);
    }

    /** The same checks near the origin: what they show at the extremes can only be a difference of position. */
    @GameTest(template = "empty", timeoutTicks = 300)
    public static void worldFeaturesWorkNearTheOrigin(GameTestHelper helper) {
        run(helper, 20_000, 20_000);
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void worldFeaturesWorkAtMixedSigns(GameTestHelper helper) {
        run(helper, CoordinateLimits.LIMIT - 64, -CoordinateLimits.LIMIT + 32);
    }

    private static void run(GameTestHelper helper, int baseX, int baseZ) {
        ServerLevel level = helper.getLevel();
        int x = (baseX >> 4 << 4) + 8;
        int z = (baseZ >> 4 << 4) + 8;
        ChunkPos chunkPos = new ChunkPos(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 2, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);

        int y = 100;
        BlockPos lamp = new BlockPos(x, y, z);
        BlockPos floor = new BlockPos(x + 4, y - 1, z);
        BlockPos spring = new BlockPos(x + 4, y, z);
        BlockPos sandPlatform = new BlockPos(x, y + 4, z + 4);
        BlockPos sand = new BlockPos(x, y + 10, z + 4);
        BlockPos poiPos = new BlockPos(x - 4, y, z);

        // A glass floor under the water and a stone platform under the sand: both stand on nothing.
        // MaxY lights, ticks and flows only the sections a view holds active.
        com.maxy.section.SectionRuntime runtime = com.maxy.section.SectionRuntime.get(level);
        java.util.UUID viewId = java.util.UUID.randomUUID();
        long sectionPos = SectionPos.asLong(chunkPos.x, SectionPos.blockToSectionCoord(y), chunkPos.z);
        runtime.updateView(viewId, sectionPos, 0);
        runtime.tick();
        helper.assertTrue(runtime.isBlockTicking(sectionPos), "The section at " + sectionPos + " is block-ticking");
        level.setBlock(floor, Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(floor.east(), Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(spring, Blocks.WATER.defaultBlockState(), 3);
        level.setBlock(sandPlatform, Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(sand, Blocks.SAND.defaultBlockState(), 3);
        level.setBlock(lamp, Blocks.GLOWSTONE.defaultBlockState(), 3);
        PoiManager poi = level.getPoiManager();
        poi.add(poiPos, BuiltInRegistries.POINT_OF_INTEREST_TYPE.getHolderOrThrow(PoiTypes.HOME));

        helper.runAfterDelay(160, () -> {
            java.util.List<String> problems = new java.util.ArrayList<>();
            try {
                if (!level.getBlockState(lamp).is(Blocks.GLOWSTONE)) {
                    problems.add("lamp: " + level.getBlockState(lamp));
                }
                // Light.
                int light = level.getBrightness(LightLayer.BLOCK, lamp.east());
                if (light != 14) {
                    problems.add("block light next to " + lamp + " is " + light);
                }
                // Fluids and scheduled ticks: a fluid reads back, and a tick scheduled at the position is kept
                // (LevelTicks keys its containers and queues by packed positions). Water spreading is not asserted: it
                // does not spread in this fixture next to the origin either, so it says nothing about position.
                if (!level.getFluidState(spring).isSource()) {
                    problems.add("spring at " + spring + " reads as " + level.getFluidState(spring));
                }
                level.scheduleTick(spring.above(5), Fluids.WATER, 1000);
                if (!level.getFluidTicks().hasScheduledTick(spring.above(5), Fluids.WATER)) {
                    problems.add("a fluid tick scheduled at " + spring.above(5) + " is not kept");
                }
                // Block ticks: the sand falls onto the platform.
                if (!level.getBlockState(sandPlatform.above()).is(Blocks.SAND) || !level.getBlockState(sand).isAir()) {
                    problems.add("sand: on platform " + level.getBlockState(sandPlatform.above()) + ", start " + level.getBlockState(sand));
                }
                // POI.
                if (poi.getInRange(type -> type.is(PoiTypes.HOME), poiPos, 8, PoiManager.Occupancy.ANY)
                        .noneMatch(record -> record.getPos().equals(poiPos))) {
                    problems.add("POI at " + poiPos + " not found");
                }
                // Network: block positions survive the wire.
                BlockState state = Blocks.STONE.defaultBlockState();
                ClientboundBlockUpdatePacket sent = new ClientboundBlockUpdatePacket(lamp, state);
                RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
                ClientboundBlockUpdatePacket.STREAM_CODEC.encode(buffer, sent);
                ClientboundBlockUpdatePacket received = ClientboundBlockUpdatePacket.STREAM_CODEC.decode(buffer);
                if (!received.getPos().equals(lamp) || received.getBlockState() != state) {
                    problems.add("block update packet for " + lamp + " arrived as " + received.getPos());
                }
                FriendlyByteBuf plain = new FriendlyByteBuf(Unpooled.buffer());
                plain.writeBlockPos(lamp);
                if (!plain.readBlockPos().equals(lamp)) {
                    problems.add("writeBlockPos round trip at " + lamp);
                }
                helper.assertTrue(problems.isEmpty(), "At " + lamp + ": " + problems);
                helper.succeed();
            } finally {
                // The GameTest world is saved between runs: leave the column as it was found.
                for (BlockPos placed : new BlockPos[] {floor, floor.east(), spring, spring.east(), sandPlatform, sandPlatform.above(), sand, lamp}) {
                    level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
                }
                runtime.removeView(viewId);
                level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 2, Unit.INSTANCE);
                poi.remove(poiPos);
            }
        });
    }
}
