package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkMapGeneratorStateAccessor;
import com.maxy.section.generation.VanillaSectionStructureIndex;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** The per-region "can a structure start near this column" answer equals asking chunk by chunk. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class StructureStartProbeGameTests {
    private StructureStartProbeGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void regionStructureProbeEqualsChunkByChunk(GameTestHelper helper) {
        ChunkGeneratorStructureState state = ((ChunkMapGeneratorStateAccessor) helper.getLevel().getChunkSource().chunkMap).maxy$generatorState();
        int yes = 0;
        int no = 0;
        for (int x = -300; x <= 300; x += 13) {
            for (int z = -300; z <= 300; z += 17) {
                ChunkPos column = new ChunkPos(x, z);
                boolean fast = VanillaSectionStructureIndex.mayHaveStarts(state, column);
                helper.assertTrue(fast == VanillaSectionStructureIndex.mayHaveStartsBruteForce(state, column),
                        "column " + x + "," + z + ": region probe " + fast + " differs from chunk by chunk");
                if (fast) {
                    yes++;
                } else {
                    no++;
                }
            }
        }
        MaxYMod.LOGGER.info("MaxY structure probe check: {} columns with a possible start, {} without", yes, no);
        helper.succeed();
    }
}
