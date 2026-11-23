package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnWindow;

import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** ColumnWindow (A2 spike): a server chunk's section slots are allocated on use, indexes never move. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class ColumnWindowGameTests {
    private ColumnWindowGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void serverChunkAllocatesSlotsOnUseAndKeepsIndexes(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!ColumnWindow.ENABLED) {
            helper.succeed();
            return;
        }

        LevelChunk chunk = new LevelChunk(level, new ChunkPos(900, 900));
        helper.assertTrue(ColumnWindow.isWindowed(chunk), "A server chunk must be windowed");
        int count = chunk.getSectionsCount();
        helper.assertTrue(count == level.getSectionsCount(),
                "The section array must keep the dimension's length, got " + count);
        LevelChunkSection[] sections = ((com.maxy.mixin.ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        int allocated = 0;
        for (LevelChunkSection section : sections) {
            if (section != null) {
                allocated++;
            }
        }
        helper.assertTrue(allocated == 0, "An empty chunk must allocate no slots, got " + allocated);

        int sectionY = SectionPos.blockToSectionCoord(level.getMinBuildHeight()) + 8;
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        helper.assertTrue(ColumnWindow.isAbsent(chunk, sectionY), "An unused slot reads as absent");
        ColumnWindow.cover(chunk, sectionY);
        helper.assertTrue(!ColumnWindow.isAbsent(chunk, sectionY), "A covered slot must be allocated");
        helper.assertTrue(chunk.getSectionIndexFromSectionY(sectionY) == index,
                "A section's index must not move when its slot is allocated");
        helper.assertTrue(chunk.getSection(index) == sections[index],
                "The section must be the one in its slot");
        helper.assertTrue(chunk.getSectionsCount() == count, "Allocating a slot must not change the length");
        helper.succeed();
    }
}
