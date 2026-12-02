package com.maxy.gametest;

import java.util.List;

import com.maxy.MaxYMod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class PoiQueryGameTests {
    private PoiQueryGameTests() {
    }

    /**
     * getInRange only visits the POI sections within its distance in Y (PoiManagerMixin); its
     * records and their order must equal vanilla's walk over every section of each column.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void boundedRangeQueryMatchesFullColumnWalk(GameTestHelper helper) {
        PoiManager poi = helper.getLevel().getPoiManager();
        Holder<PoiType> home = BuiltInRegistries.POINT_OF_INTEREST_TYPE.getHolderOrThrow(PoiTypes.HOME);
        BlockPos center = new BlockPos(30_000, 0, 30_000);
        List<BlockPos> placed = List.of(
                center, center.offset(5, -35, 3), center.offset(-20, 30, 10), center.offset(0, 39, 0),
                center.offset(0, 41, 0), center.offset(30, 0, -30), center.offset(3, 200, 3), center.offset(-3, -60, -3));
        placed.forEach(pos -> poi.add(pos, home));
        try {
            int distance = 40;
            List<BlockPos> bounded = poi.getInRange(type -> type.is(PoiTypes.HOME), center, distance, PoiManager.Occupancy.ANY)
                    .map(PoiRecord::getPos).toList();
            List<BlockPos> full = ChunkPos.rangeClosed(new ChunkPos(center), Math.floorDiv(distance, 16) + 1)
                    .flatMap(chunk -> poi.getInChunk(type -> type.is(PoiTypes.HOME), chunk, PoiManager.Occupancy.ANY))
                    .map(PoiRecord::getPos)
                    .filter(pos -> Math.abs(pos.getX() - center.getX()) <= distance
                            && Math.abs(pos.getZ() - center.getZ()) <= distance
                            && pos.distSqr(center) <= (double) distance * distance)
                    .toList();
            helper.assertTrue(bounded.equals(full), "Bounded query " + bounded + " differs from full walk " + full);
            helper.assertTrue(bounded.size() == 4, "Expected 4 records within 40 blocks, got " + bounded);
            // Outside a generate-on-read band the query's horizontal range bounds the height too (PoiManagerMixin).
            helper.assertTrue(poi.getInSquare(type -> type.is(PoiTypes.HOME), center, 10, PoiManager.Occupancy.ANY)
                    .noneMatch(record -> record.getPos().getY() == 200),
                    "getInSquare(10) must not reach a POI 200 blocks up");
            helper.assertTrue(poi.getInSquare(type -> type.is(PoiTypes.HOME), center, 250, PoiManager.Occupancy.ANY)
                    .anyMatch(record -> record.getPos().getY() == 200),
                    "getInSquare(250) reaches a POI 200 blocks up");
        } finally {
            placed.forEach(poi::remove);
        }
        helper.succeed();
    }
}
