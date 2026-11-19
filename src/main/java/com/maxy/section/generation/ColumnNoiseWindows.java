package com.maxy.section.generation;

import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;
import com.maxy.section.SectionRuntime;

import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/** Resolves a generator's {@link ColumnNoiseWindow} into the noise settings MaxY evaluates for a column. */
public final class ColumnNoiseWindows {
    private ColumnNoiseWindows() {
    }

    public static boolean windowed(NoiseBasedChunkGenerator generator) {
        return MaxYApi.columnNoiseWindow(generator) != null;
    }

    /**
     * The noise range evaluated for chunk column (chunkX, chunkZ)'s column-level values:
     * {@code full} without a window, else the declared window widened to whole cells (in vanilla's
     * cell grid, {@code floorDiv(y, cellHeight)}) and clipped to {@code full}'s cells. A window that
     * misses the noise range or exceeds {@link MaxYApi#MAX_FULL_EVALUATION_NOISE_HEIGHT} crashes
     * the server (next tick) and throws.
     */
    public static NoiseSettings forColumn(
            NoiseBasedChunkGenerator generator, NoiseSettings full, int chunkX, int chunkZ, RandomState randomState) {
        ColumnNoiseWindow window = MaxYApi.columnNoiseWindow(generator);
        if (window == null) {
            return full;
        }
        ColumnNoiseWindow.Range range = window.range(new ChunkPos(chunkX, chunkZ), randomState);
        int cellHeight = full.getCellHeight();
        int fullMinCell = Mth.floorDiv(full.minY(), cellHeight);
        int fullEndCell = fullMinCell + Mth.floorDiv(full.height(), cellHeight);
        String problem = null;
        int minCell = 0;
        int endCell = 0;
        if (range == null || range.maxY() < range.minY()) {
            problem = "an empty range " + range;
        } else {
            minCell = Math.max(Mth.floorDiv(range.minY(), cellHeight), fullMinCell);
            endCell = Math.min(Mth.floorDiv(range.maxY(), cellHeight) + 1, fullEndCell);
            if (endCell <= minCell) {
                problem = "range " + range + " outside the noise range";
            } else if ((endCell - minCell) * cellHeight > MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT) {
                problem = "range " + range + " of " + (endCell - minCell) * cellHeight + " blocks; MaxY evaluates at most "
                        + MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT;
            }
        }
        if (problem != null) {
            String message = "MaxY: the ColumnNoiseWindow of " + generator.generatorSettings().unwrapKey().orElse(null)
                    + " declared " + problem + " for column [" + chunkX + ", " + chunkZ + "]. Generation there is refused.";
            SectionRuntime.requestCrash(message);
            throw new IllegalStateException(message);
        }
        return new NoiseSettings(minCell * cellHeight, (endCell - minCell) * cellHeight,
                full.noiseSizeHorizontal(), full.noiseSizeVertical());
    }
}
