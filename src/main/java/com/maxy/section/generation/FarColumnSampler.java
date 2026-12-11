package com.maxy.section.generation;

import java.util.List;

import javax.annotation.Nullable;

import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.MaxYApi;
import com.maxy.section.FarColumns;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * A distant view's block columns of a noise level, sampled from the density function one block column at a time: the
 * heights are looked for within the column's {@code ColumnNoiseWindow}, the caller makes the default surface range of
 * them, the generator's {@code FarSections} adjusts the sections, and every declared surface section is sampled. No
 * chunk is made or loaded.
 *
 * <p>One instance per request, made on any thread and used by that thread only.</p>
 */
public final class FarColumnSampler {
    /** The tallest level an unmodified Distant Horizons can hold: it stores heights in 12 bits. */
    public static final int MAX_HEIGHT = 4096;

    /** A sampled column, and the surface sections it was declared with. */
    public record Column(int[] surface, List<FarColumns.Segment> segments) {
    }

    private final ServerLevel level;
    private final NoiseBasedChunkGenerator generator;
    private final RandomState randomState;
    private final DensityFunction density;
    private final Aquifer.FluidPicker fluids;
    private final NoiseSettings noise;

    private FarColumnSampler(ServerLevel level, NoiseBasedChunkGenerator generator) {
        this.level = level;
        this.generator = generator;
        this.randomState = level.getChunkSource().randomState();
        this.density = VanillaColumnWindows.cachePerColumn(this.randomState.router().finalDensity());
        NoiseGeneratorSettings settings = generator.generatorSettings().value();
        this.fluids = ColumnHeightmapSampler.fluidPicker(settings);
        this.noise = settings.noiseSettings();
    }

    /**
     * Null when the level is not one MaxY manages with a noise generator, or is too tall for the installed Distant
     * Horizons ({@code paged}: it cuts tall levels into vertical pages).
     */
    @Nullable
    public static FarColumnSampler of(ServerLevel level, boolean paged) {
        return SectionWorldgenEntry.isManaged(level)
                && (paged || level.getHeight() <= MAX_HEIGHT)
                && level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator noise
                ? new FarColumnSampler(level, noise) : null;
    }

    /** The fluid at a block that is {@link FarColumns.Kind#FLUID}. */
    public BlockState fluid(int x, int y, int z) {
        return this.fluids.computeFluid(x, y, z).at(y);
    }

    /** What the ground is made of below its surface blocks. */
    public BlockState ground() {
        return this.generator.generatorSettings().value().defaultBlock();
    }

    private FarColumns.Kind kind(int x, int y, int z) {
        // Outside the noise range the generator makes air.
        if (y < this.noise.minY() || y >= this.noise.minY() + this.noise.height()) {
            return FarColumns.Kind.AIR;
        }
        if (this.density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0.0) {
            return FarColumns.Kind.SOLID;
        }
        return this.fluid(x, y, z).isAir() ? FarColumns.Kind.AIR : FarColumns.Kind.FLUID;
    }

    /** {@code {floor, top}} of the block column at {@code (x, z)} (see {@link FarColumns#heights}). */
    public int[] heights(int x, int z) {
        int from = Math.max(this.level.getMinBuildHeight(), this.noise.minY());
        int to = Math.min(this.level.getMaxBuildHeight(), this.noise.minY() + this.noise.height());
        ColumnNoiseWindow window = MaxYApi.columnNoiseWindow(this.generator);
        if (window != null) {
            // As the column's other values are read: above the window is air.
            ColumnNoiseWindow.Range range = window.range(new ChunkPos(x >> 4, z >> 4), this.randomState);
            from = Math.max(from, Math.min(to - 1, range.minY()));
            to = Math.min(to, Math.max(from + 1, range.maxY() + 1));
        }
        return FarColumns.heights(from, to, y -> this.kind(x, y, z));
    }

    /**
     * The column at block {@code (x, z)}, covering the whole level.
     *
     * @param lowest the default surface range's bottom height
     * @param highest the default surface range's top height
     */
    public Column column(int x, int z, int lowest, int highest) {
        SectionRuntime.Declaration declared = SectionRuntime.declare(this.generator, this.randomState,
                new ChunkPos(x >> 4, z >> 4), lowest, highest, this.level.getMinSection(), this.level.getMaxSection());
        return new Column(declared.surface(), FarColumns.segments(
                this.level.getMinBuildHeight(), this.level.getMaxBuildHeight(),
                declared.surface(), declared.air(), y -> this.kind(x, y, z)));
    }
}
