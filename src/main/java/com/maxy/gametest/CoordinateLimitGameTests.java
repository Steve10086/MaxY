package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.world.CoordinateLimits;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** A1: BlockPos packs 21/22/21 bits and every coordinate bound is the 1.0 limit. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class CoordinateLimitGameTests {
    private CoordinateLimitGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void blockPosPacksTheLimitOnEveryAxis(GameTestHelper helper) {
        helper.assertTrue(BlockPos.PACKED_Y_LENGTH == 22, "Y must have 22 bits, got " + BlockPos.PACKED_Y_LENGTH);
        int limit = CoordinateLimits.LIMIT;
        int[] values = {-limit, -limit + 1, -1, 0, 1, limit - 1, limit};
        for (int x : values) {
            for (int y : values) {
                for (int z : values) {
                    long packed = BlockPos.asLong(x, y, z);
                    BlockPos back = BlockPos.of(packed);
                    helper.assertTrue(back.getX() == x && back.getY() == y && back.getZ() == z,
                            "Round trip failed at " + x + "," + y + "," + z + " -> " + back);
                    helper.assertTrue(BlockPos.getX(packed) == x && BlockPos.getY(packed) == y && BlockPos.getZ(packed) == z,
                            "Unpack failed at " + x + "," + y + "," + z);
                }
            }
        }
        // Past the packing the values wrap, which is why every bound below is the limit.
        helper.assertTrue(BlockPos.getY(BlockPos.asLong(0, 2_097_152, 0)) != 2_097_152, "Y packs 22 bits and no more");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void dimensionHeightLimitFollowsThePacking(GameTestHelper helper) {
        helper.assertTrue(DimensionType.MAX_Y >= 2_000_000, "DimensionType.MAX_Y " + DimensionType.MAX_Y);
        helper.assertTrue(DimensionType.MIN_Y <= -2_000_000, "DimensionType.MIN_Y " + DimensionType.MIN_Y);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void worldBoundsAreTheLimit(GameTestHelper helper) {
        int limit = CoordinateLimits.LIMIT;
        helper.assertTrue(Level.isInSpawnableBounds(new BlockPos(limit - 1, limit - 1, limit - 1)), "inside the limit is spawnable");
        helper.assertFalse(Level.isInSpawnableBounds(new BlockPos(limit, 0, 0)), "X at the limit is out");
        helper.assertFalse(Level.isInSpawnableBounds(new BlockPos(0, 0, limit)), "Z at the limit is out");
        helper.assertFalse(Level.isInSpawnableBounds(new BlockPos(0, limit, 0)), "Y at the limit is out");
        helper.assertFalse(Level.isInSpawnableBounds(new BlockPos(-limit - 1, 0, 0)), "X below -limit is out");
        helper.assertTrue(helper.getLevel().getWorldBorder().getAbsoluteMaxSize() == limit,
                "The border's absolute maximum is " + helper.getLevel().getWorldBorder().getAbsoluteMaxSize());
        helper.assertTrue(helper.getLevel().getServer().getAbsoluteMaxWorldSize() == limit, "Server max world size");
        helper.succeed();
    }
}
