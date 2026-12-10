package com.maxy.mixin;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.section.FarColumns;
import com.maxy.section.generation.FarColumnSampler;
import com.maxy.section.generation.SectionWorldgenEntry;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;

import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Distant Horizons' coarse far terrain for MaxY's noise levels: the generator's {@code FarSections} shape the columns as
 * they shape MaxY's far ring (see {@link FarColumnSampler}), so a generator built on MaxY's API appears in the distance
 * with no code of its own for Distant Horizons. Other levels, and the finest detail (Distant Horizons' own chunk
 * generator), are untouched. Skipped when Distant Horizons is not installed.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.worldGeneration.DhRoughSurfaceGenerator", remap = false)
public abstract class DistantHorizonsRoughGeneratorMixin {
    /** Blocks of the biome's surface block on top of the ground: a step this high still looks like the surface. */
    @Unique
    private static final int MAXY_SKIN = 4;

    @Shadow
    @Final
    private IServerLevelWrapper serverLevelWrapper;

    @Shadow
    @Final
    private IBlockStateWrapper waterBlock;

    @Shadow
    @Final
    private IBlockStateWrapper iceBlock;

    @Shadow
    @Final
    private IBlockStateWrapper snowBlock;

    @Shadow
    private IBlockStateWrapper getSurfaceBlockState(IBiomeWrapper biome, int blockX, int blockZ) {
        throw new AssertionError();
    }

    @Inject(method = "generateSurface", at = @At("HEAD"), cancellable = true)
    private void maxy$generate(int chunkPosMinX, int chunkPosMinZ, int posX, int posZ, byte detailLevel,
            IDhApiFullDataSource source, EDhApiDistantGeneratorMode mode, Consumer<IDhApiFullDataSource> consumer,
            CallbackInfo ci) {
        ServerLevel level = (ServerLevel) this.serverLevelWrapper.getWrappedMcObject();
        FarColumnSampler sampler = FarColumnSampler.of(level);
        if (sampler == null) {
            return;
        }
        ci.cancel();

        int width = source.getWidthInDataColumns();
        int step = 1 << detailLevel;
        // One column in four is sampled, as Distant Horizons does; the rest are blended from their neighbours.
        int side = width / 2;
        int[][] heights = new int[side * side][];
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) {
                heights[x * side + z] = sampler.heights(
                        chunkPosMinX * 16 + 2 * x * step, chunkPosMinZ * 16 + 2 * z * step);
            }
        }
        int[][] ranges = FarColumns.around(heights, side);
        List<List<FarColumns.Segment>> sampled = new ArrayList<>(side * side);
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) {
                int[] range = ranges[x * side + z];
                sampled.add(sampler.column(
                        chunkPosMinX * 16 + 2 * x * step, chunkPosMinZ * 16 + 2 * z * step, range[0], range[1]));
            }
        }
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < width; z++) {
                int x0 = x & ~1;
                int z0 = z & ~1;
                int x1 = Math.min(x0 + 2, width - 2);
                int z1 = Math.min(z0 + 2, width - 2);
                double tx = x1 == x0 ? 0 : (x - x0) / 2.0;
                double tz = z1 == z0 ? 0 : (z - z0) / 2.0;
                int row0 = x0 / 2 * (width / 2);
                int row1 = x1 / 2 * (width / 2);
                List<FarColumns.Segment> column = FarColumns.blend(
                        FarColumns.blend(sampled.get(row0 + z0 / 2), sampled.get(row1 + z0 / 2), tx),
                        FarColumns.blend(sampled.get(row0 + z1 / 2), sampled.get(row1 + z1 / 2), tx),
                        tz);
                source.setApiDataPointColumn(x, z, EDhApiWorldGenerationStep.SURFACE, this.maxy$points(
                        level, sampler, column, chunkPosMinX * 16 + x * step, chunkPosMinZ * 16 + z * step));
            }
        }
        consumer.accept(source);
    }

    @Unique
    private List<DhApiTerrainDataPoint> maxy$points(
            ServerLevel level, FarColumnSampler sampler, List<FarColumns.Segment> column, int x, int z) {
        int minY = level.getMinBuildHeight();
        List<DhApiTerrainDataPoint> points = new ArrayList<>(column.size() + 1);
        for (int i = 0; i < column.size(); i++) {
            FarColumns.Segment segment = column.get(i);
            FarColumns.Segment above = i + 1 < column.size() ? column.get(i + 1) : null;
            boolean open = above == null || above.kind() == FarColumns.Kind.AIR;
            IBiomeWrapper biome = BiomeWrapper.getBiomeWrapper(SectionWorldgenEntry.noiseBiome(level,
                    QuartPos.fromBlock(x), QuartPos.fromBlock(segment.top() - 1), QuartPos.fromBlock(z)),
                    this.serverLevelWrapper);
            int bottom = segment.bottom() - minY;
            int top = segment.top() - minY;
            switch (segment.kind()) {
                case AIR -> points.add(DhApiTerrainDataPoint.create(
                        (byte) 0, 0, 15, bottom, top, BlockStateWrapper.AIR, biome));
                case FLUID -> {
                    BlockState state = sampler.fluid(x, segment.bottom(), z);
                    boolean water = state.is(Blocks.WATER);
                    IBlockStateWrapper block = water
                            ? this.waterBlock : BlockStateWrapper.fromBlockState(state, this.serverLevelWrapper);
                    boolean frozen = water && open && biome.isColdBiome();
                    if (!frozen || top - bottom > 1) {
                        points.add(DhApiTerrainDataPoint.create((byte) 0, block.getLightEmission(), 15,
                                bottom, frozen ? top - 1 : top, block, biome));
                    }
                    if (frozen) {
                        points.add(DhApiTerrainDataPoint.create(
                                (byte) 0, 0, 15, top - 1, top, this.iceBlock, biome));
                    }
                }
                case SOLID -> {
                    IBlockStateWrapper block = open && biome.isColdBiome()
                            ? this.snowBlock : this.getSurfaceBlockState(biome, x, z);
                    int light = above != null && above.kind() == FarColumns.Kind.FLUID
                            ? Math.max(0, 15 - (above.top() - above.bottom())) : 15;
                    int skin = Math.max(bottom, top - MAXY_SKIN);
                    if (skin > bottom) {
                        points.add(DhApiTerrainDataPoint.create((byte) 0, 0, light, bottom, skin,
                                BlockStateWrapper.fromBlockState(sampler.ground(), this.serverLevelWrapper), biome));
                    }
                    points.add(DhApiTerrainDataPoint.create(
                            (byte) 0, block.getLightEmission(), light, skin, top, block, biome));
                }
            }
        }
        return points;
    }
}
