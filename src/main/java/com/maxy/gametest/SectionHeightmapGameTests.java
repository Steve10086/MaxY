package com.maxy.gametest;

import java.lang.reflect.Method;

import com.maxy.MaxYMod;
import com.maxy.mixin.HeightmapAccessor;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.ColumnMetadata;

import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SectionHeightmapGameTests {
    private SectionHeightmapGameTests() {
    }

    /** Installing a section below y=0: its blocks and its empty columns move only the surfaces they should. */
    @GameTest(template = "empty")
    public static void sectionInstallKeepsHeightsBelowZero(GameTestHelper helper) throws ReflectiveOperationException {
        ServerLevel level = helper.getLevel();
        // A chunk that is not in the world, so nothing there is touched.
        LevelChunk chunk = new LevelChunk(level, new ChunkPos(1000, 1000));
        Heightmap heightmap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);
        // Section -3 holds y -48..-33, with one block at y -46 in columns 0 and 3.
        LevelChunkSection section = new LevelChunkSection(level.registryAccess().registryOrThrow(Registries.BIOME));
        section.setBlockState(0, 2, 0, Blocks.STONE.defaultBlockState(), false);
        section.setBlockState(3, 2, 0, Blocks.STONE.defaultBlockState(), false);
        int[] before = {-38, -38, -60, -60};
        for (int x = 0; x < before.length; x++) {
            ((HeightmapAccessor) heightmap).maxy$setHeight(x, 0, before[x]);
        }

        Method update = SectionRuntime.class.getDeclaredMethod(
                "updateHeightmapsForSection", LevelChunk.class, int.class, LevelChunkSection.class, ColumnMetadata.class);
        update.setAccessible(true);
        update.invoke(null, chunk, -3, section, null);

        // Lowered to the block, lowered to nothing, untouched below the section, raised to the block.
        int[] expected = {-45, chunk.getMinBuildHeight(), -60, -45};
        int[] actual = new int[expected.length];
        for (int x = 0; x < actual.length; x++) {
            actual[x] = heightmap.getFirstAvailable(x, 0);
        }
        helper.assertTrue(java.util.Arrays.equals(expected, actual),
                "expected=" + java.util.Arrays.toString(expected) + " actual=" + java.util.Arrays.toString(actual));
        helper.succeed();
    }
}
