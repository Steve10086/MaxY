package com.maxy.gametest;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Queue;
import java.util.function.BooleanSupplier;

import com.maxy.MaxYMod;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ChunkMap;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class ChunkUnloadGameTests {
    private ChunkUnloadGameTests() {
    }

    /** Server stop drains with a supplier that is always true: a runnable that re-queues itself must not hold the call. */
    @GameTest(template = "empty")
    @SuppressWarnings("unchecked")
    public static void requeuedUnloadWaitsForTheNextCall(GameTestHelper helper) throws ReflectiveOperationException {
        ChunkMap chunkMap = helper.getLevel().getChunkSource().chunkMap;
        Field field = ChunkMap.class.getDeclaredField("unloadQueue");
        field.setAccessible(true);
        Queue<Runnable> queue = (Queue<Runnable>) field.get(chunkMap);
        Method processUnloads = ChunkMap.class.getDeclaredMethod("processUnloads", BooleanSupplier.class);
        processUnloads.setAccessible(true);

        int[] runs = {0};
        Runnable[] again = new Runnable[1];
        // Bounded, so that the unfixed drain fails the test instead of hanging the server.
        again[0] = () -> {
            if (++runs[0] < 1000) {
                queue.add(again[0]);
            }
        };
        queue.add(again[0]);
        processUnloads.invoke(chunkMap, (BooleanSupplier) () -> true);
        boolean stillQueued = queue.remove(again[0]);

        helper.assertTrue(runs[0] == 1 && stillQueued, "runs=" + runs[0] + " stillQueued=" + stillQueued);
        helper.succeed();
    }
}
