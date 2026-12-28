package com.maxy.mixin;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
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
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.pos.VerticalPages;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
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

    /**
     * Vertical margin per detail level (in blocks) around a {@link VerticalPages#PAGE_HEIGHT} boundary within which
     * the adjacent page is also emitted. Scaling with {@code detailLevel} guarantees monotonically nested page
     * coverage ({@code parentPages ⊇ childPages}) across LOD transitions without emitting spurious pages at {@code d=0}.
     */
    @Unique
    private static final int MAXY_PAGE_MARGIN_PER_DETAIL = 32;

    /** Whether the installed Distant Horizons cuts tall levels into vertical pages (our build; the official one does not). */
    @Unique
    private static final boolean MAXY_PAGES = DistantHorizonsRoughGeneratorMixin.class.getClassLoader()
            .getResource("com/seibel/distanthorizons/core/pos/VerticalPages.class") != null;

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

    @Unique
    private final ConcurrentHashMap<Holder<Biome>, IBlockStateWrapper> maxy$surfaceBlocks = new ConcurrentHashMap<>();

    @Inject(method = "generateSurface", at = @At("HEAD"), cancellable = true)
    private void maxy$generate(int chunkPosMinX, int chunkPosMinZ, int posX, int posZ, byte detailLevel,
            IDhApiFullDataSource source, EDhApiDistantGeneratorMode mode, Consumer<IDhApiFullDataSource> consumer,
            CallbackInfo ci) {
        ServerLevel level = (ServerLevel) this.serverLevelWrapper.getWrappedMcObject();
        FarColumnSampler sampler = FarColumnSampler.of(level, MAXY_PAGES);
        if (sampler == null) {
            return;
        }
        ci.cancel();

        int width = source.getWidthInDataColumns();
        int step = 1 << detailLevel;
        boolean paged = level.getHeight() > FarColumnSampler.MAX_HEIGHT;
        // One column in four is sampled, as Distant Horizons does; the rest are blended from their neighbours. A paged
        // level also takes the heights one sample past the node's edges: a drop there must reach the pages it spans.
        int side = width / 2;
        int border = paged ? 1 : 0;
        int wide = side + 2 * border;
        int[][] heights = new int[wide * wide][];
        for (int x = 0; x < wide; x++) {
            for (int z = 0; z < wide; z++) {
                heights[x * wide + z] = sampler.heights(
                        chunkPosMinX * 16 + 2 * (x - border) * step, chunkPosMinZ * 16 + 2 * (z - border) * step);
            }
        }
        int[][] ranges = FarColumns.around(heights, wide);
        List<List<FarColumns.Segment>> sampled = new ArrayList<>(side * side);
        // Page 0 marks the section generated; the others are the pages a declared surface section is on.
        BitSet pages = new BitSet();
        pages.set(0);
        for (int x = 0; x < side; x++) {
            for (int z = 0; z < side; z++) {
                int[] range = ranges[(x + border) * wide + z + border];
                FarColumnSampler.Column column = sampler.column(
                        chunkPosMinX * 16 + 2 * x * step, chunkPosMinZ * 16 + 2 * z * step, range[0], range[1]);
                sampled.add(column.segments());
                if (paged) {
                    int pageMargin = detailLevel * MAXY_PAGE_MARGIN_PER_DETAIL;
                    for (int section : column.surface()) {
                        int y = section * 16 - level.getMinBuildHeight();
                        if (y >= 0 && y < level.getHeight()) {
                            int page = y / VerticalPages.PAGE_HEIGHT;
                            pages.set(page);
                            if (pageMargin > 0) {
                                int rem = y % VerticalPages.PAGE_HEIGHT;
                                if (rem < pageMargin && page > 0) {
                                    pages.set(page - 1);
                                }
                                if (rem + 16 > VerticalPages.PAGE_HEIGHT - pageMargin
                                        && (page + 1) * VerticalPages.PAGE_HEIGHT < level.getHeight()) {
                                    pages.set(page + 1);
                                }
                            }
                        }
                    }
                }
            }
        }
        IBlockStateWrapper groundBlock = BlockStateWrapper.fromBlockState(sampler.ground(), this.serverLevelWrapper);
        List<List<DhApiTerrainDataPoint>> columns = new ArrayList<>(width * width);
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
                columns.add(this.maxy$points(
                        level, sampler, groundBlock, column, chunkPosMinX * 16 + x * step, chunkPosMinZ * 16 + z * step));
            }
        }
        for (int page = pages.nextSetBit(0); page >= 0; page = pages.nextSetBit(page + 1)) {
            IDhApiFullDataSource target = page == 0 ? source : ((FullDataSourceV2) source).addPage(page);
            for (int x = 0; x < width; x++) {
                for (int z = 0; z < width; z++) {
                    List<DhApiTerrainDataPoint> points = columns.get(x * width + z);
                    target.setApiDataPointColumn(x, z, EDhApiWorldGenerationStep.SURFACE,
                            paged ? maxy$page(points, page * VerticalPages.PAGE_HEIGHT) : points);
                }
            }
        }
        consumer.accept(source);
    }

    /** The part of a column on the page starting {@code base} blocks above the level's bottom, relative to it. */
    @Unique
    private static List<DhApiTerrainDataPoint> maxy$page(List<DhApiTerrainDataPoint> points, int base) {
        List<DhApiTerrainDataPoint> page = new ArrayList<>(4);
        for (DhApiTerrainDataPoint point : points) {
            int bottom = Math.max(0, point.bottomYBlockPos - base);
            int top = Math.min(VerticalPages.PAGE_HEIGHT, point.topYBlockPos - base);
            if (top > bottom) {
                page.add(DhApiTerrainDataPoint.create(point.detailLevel, point.blockLightLevel, point.skyLightLevel,
                        bottom, top, point.blockStateWrapper, point.biomeWrapper));
            }
        }
        return page;
    }

    @Unique
    private List<DhApiTerrainDataPoint> maxy$points(
            ServerLevel level, FarColumnSampler sampler, IBlockStateWrapper groundBlock,
            List<FarColumns.Segment> column, int x, int z) {
        int minY = level.getMinBuildHeight();
        List<DhApiTerrainDataPoint> points = new ArrayList<>(column.size() + 1);
        for (int i = 0; i < column.size(); i++) {
            FarColumns.Segment segment = column.get(i);
            FarColumns.Segment above = i + 1 < column.size() ? column.get(i + 1) : null;
            boolean open = above == null || above.kind() == FarColumns.Kind.AIR;
            Holder<Biome> biomeHolder = sampler.noiseBiome(
                    QuartPos.fromBlock(x), QuartPos.fromBlock(segment.top() - 1), QuartPos.fromBlock(z));
            IBiomeWrapper biome = BiomeWrapper.getBiomeWrapper(biomeHolder, this.serverLevelWrapper);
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
                            ? this.snowBlock
                            : this.maxy$surfaceBlock(sampler, biomeHolder, x, segment.top() - 1, z);
                    int light = above != null && above.kind() == FarColumns.Kind.FLUID
                            ? Math.max(0, 15 - (above.top() - above.bottom())) : 15;
                    int skin = Math.max(bottom, top - MAXY_SKIN);
                    if (skin > bottom) {
                        points.add(DhApiTerrainDataPoint.create((byte) 0, 0, light, bottom, skin,
                                groundBlock, biome));
                    }
                    points.add(DhApiTerrainDataPoint.create(
                            (byte) 0, block.getLightEmission(), light, skin, top, block, biome));
                }
            }
        }
        return points;
    }

    @Unique
    private IBlockStateWrapper maxy$surfaceBlock(
            FarColumnSampler sampler, Holder<Biome> biomeHolder, int x, int surfaceY, int z) {
        IBlockStateWrapper cached = this.maxy$surfaceBlocks.get(biomeHolder);
        if (cached != null) {
            return cached;
        }
        return this.maxy$surfaceBlocks.computeIfAbsent(biomeHolder, b -> BlockStateWrapper.fromBlockState(
                sampler.surfaceBlock(b, x, surfaceY, z), this.serverLevelWrapper));
    }
}
