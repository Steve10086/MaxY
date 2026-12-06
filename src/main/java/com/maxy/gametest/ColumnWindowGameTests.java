package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** ColumnSections: a server chunk keeps its sections in a table by Y, whatever the dimension's height. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class ColumnWindowGameTests {
    private ColumnWindowGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void serverChunkHoldsSectionsOnlyWhereUsed(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!ColumnSections.ENABLED) {
            helper.succeed();
            return;
        }

        LevelChunk chunk = new LevelChunk(level, new ChunkPos(900, 900));
        helper.assertTrue(ColumnSections.isSparse(chunk), "A server chunk must be sparse");
        helper.assertTrue(chunk.getSectionsCount() == level.getSectionsCount(), "Indexes stay the dimension's");
        helper.assertTrue(((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSectionsArray().length == 0,
                "A sparse chunk has no section array");
        int[] held = {0};
        ColumnSections.forEach(chunk, (y, section) -> held[0]++);
        helper.assertTrue(held[0] == 0, "An empty chunk holds no section, got " + held[0]);

        int sectionY = chunk.getMinSection() + 8;
        helper.assertTrue(ColumnSections.peek(chunk, sectionY) == null, "An unused Y has no section");
        LevelChunkSection section = ColumnSections.require(chunk, sectionY);
        helper.assertTrue(ColumnSections.peek(chunk, sectionY) == section, "A required section is held");
        helper.assertTrue(chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY)) == section,
                "The vanilla index reaches the same section");
        ColumnSections.release(chunk, sectionY);
        helper.assertTrue(ColumnSections.peek(chunk, sectionY) == null, "A released section is gone");
        helper.succeed();
    }

    /** The arrays a chunk keeps do not grow with the dimension's height: none at all. */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void chunkArraysAreEmptyWhateverTheHeight(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer().getLevel(com.maxy.section.generation.SectionWorldgenEntry.TALL_DIMENSION);
        if (tall == null || !ColumnSections.ENABLED) {
            helper.succeed();
            return;
        }

        LevelChunk chunk = new LevelChunk(tall, new ChunkPos(901, 901));
        helper.assertTrue(((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSectionsArray().length == 0,
                "LevelChunk sections: " + ((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSectionsArray().length);
        helper.assertTrue(chunk.getPostProcessing().length == 0, "LevelChunk post-processing: " + chunk.getPostProcessing().length);
        net.minecraft.world.level.chunk.ProtoChunk proto = new net.minecraft.world.level.chunk.ProtoChunk(
                new ChunkPos(902, 902), net.minecraft.world.level.chunk.UpgradeData.EMPTY, tall,
                tall.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME), null);
        helper.assertTrue(proto.getSections().length == 0, "ProtoChunk sections: " + proto.getSections().length);
        helper.assertTrue(proto.getPostProcessing().length == 0, "ProtoChunk post-processing: " + proto.getPostProcessing().length);
        helper.succeed();
    }

    /**
     * Two players in one column far apart: sections at both ends of the dimension are held together, each keeps its
     * blocks, and neither disturbs the other (the failure of a single sliding window).
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void sectionsFarApartInOneColumnCoexist(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer().getLevel(com.maxy.section.generation.SectionWorldgenEntry.TALL_DIMENSION);
        if (tall == null || !ColumnSections.ENABLED) {
            helper.succeed();
            return;
        }

        LevelChunk chunk = new LevelChunk(tall, new ChunkPos(903, 903));
        int low = chunk.getMinSection() + 1;
        int high = chunk.getMaxSection() - 2;
        ColumnSections.require(chunk, low).setBlockState(3, 5, 4, Blocks.STONE.defaultBlockState());
        ColumnSections.require(chunk, high).setBlockState(6, 7, 9, Blocks.DIRT.defaultBlockState());
        ColumnSections.require(chunk, low + 1);

        helper.assertTrue(ColumnSections.peek(chunk, low).getBlockState(3, 5, 4).is(Blocks.STONE), "The low section keeps its block");
        helper.assertTrue(ColumnSections.peek(chunk, high).getBlockState(6, 7, 9).is(Blocks.DIRT), "The high section keeps its block");
        int[] held = {0};
        ColumnSections.forEach(chunk, (y, section) -> held[0]++);
        helper.assertTrue(held[0] == 3, "The chunk holds exactly the three sections, got " + held[0]);
        helper.assertTrue(chunk.getHighestFilledSectionIndex() == high - chunk.getMinSection(), "The highest filled section is the top one");
        helper.succeed();
    }

    /**
     * A heightmap looks for a column's new top only through the sections the chunk holds (vanilla reads block by block down
     * to the level's minimum). With the top block gone the next block below is found across sections that are not held, and
     * with none left in the held sections the height stops at the bottom of the lowest one instead of the level's bottom.
     */
    @GameTest(template = "empty", timeoutTicks = 100)
    public static void heightmapRemovalLooksOnlyThroughHeldSections(GameTestHelper helper) {
        ServerLevel tall = helper.getLevel().getServer().getLevel(com.maxy.section.generation.SectionWorldgenEntry.TALL_DIMENSION);
        if (tall == null || !ColumnSections.ENABLED) {
            helper.succeed();
            return;
        }

        LevelChunk chunk = new LevelChunk(tall, new ChunkPos(905, 905));
        int low = chunk.getMinSection() + 3;
        int high = chunk.getMinSection() + 40;
        int lowY = SectionPos.sectionToBlockCoord(low) + 5;
        int highY = SectionPos.sectionToBlockCoord(high) + 9;
        net.minecraft.world.level.block.state.BlockState stone = Blocks.STONE.defaultBlockState();
        net.minecraft.world.level.block.state.BlockState air = Blocks.AIR.defaultBlockState();
        LevelChunkSection lowSection = ColumnSections.require(chunk, low);
        LevelChunkSection highSection = ColumnSections.require(chunk, high);
        net.minecraft.world.level.levelgen.Heightmap map = chunk.getOrCreateHeightmapUnprimed(
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE);

        lowSection.setBlockState(0, 5, 0, stone, false);
        highSection.setBlockState(0, 9, 0, stone, false);
        net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(chunk,
                java.util.EnumSet.of(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE));
        helper.assertTrue(map.getFirstAvailable(0, 0) == highY + 1, "Priming finds the top block, got " + map.getFirstAvailable(0, 0));
        helper.assertTrue(map.getFirstAvailable(1, 0) == chunk.getMinBuildHeight(), "An empty column primes to the bottom");

        highSection.setBlockState(0, 9, 0, air, false);
        helper.assertTrue(map.update(0, highY, 0, air), "Removing the top changes the height");
        helper.assertTrue(map.getFirstAvailable(0, 0) == lowY + 1,
                "The next block below is found across the sections not held, got " + map.getFirstAvailable(0, 0));

        lowSection.setBlockState(0, 5, 0, air, false);
        helper.assertTrue(map.update(0, lowY, 0, air), "Removing the last block changes the height");
        helper.assertTrue(map.getFirstAvailable(0, 0) == SectionPos.sectionToBlockCoord(low),
                "With none left the height is the bottom of the lowest held section, got " + map.getFirstAvailable(0, 0));
        helper.succeed();
    }
}
