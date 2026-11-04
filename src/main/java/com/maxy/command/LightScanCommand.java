package com.maxy.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionHolder;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionSkyLightSources;
import com.maxy.section.store.ColumnStore;
import com.maxy.section.store.SectionData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Read-only diagnostic scan for natural sky-light shadow/DataLayer mismatches.
 *
 * <p>This class never queues light data, never writes blocks, never loads chunks and never
 * rebuilds the shadow source map. It only observes chunks that MaxY already has loaded.</p>
 */
public final class LightScanCommand {
    private static final int MAX_SUSPICIOUS_SAMPLES = 5000;
    private static final int TOP_SAMPLES = 10;
    private static final int NARROW_NEIGHBOR_THRESHOLD = 3;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private LightScanCommand() {
    }

    public static int execute(CommandSourceStack source, int radiusChunks) {
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            source.sendFailure(Component.literal("MaxY: no section runtime for this dimension."));
            return 0;
        }

        BlockPos center = BlockPos.containing(source.getPosition());
        ScanReport report = scan(level, runtime, radiusChunks, center);
        Path logPath = writeReport(source, report);
        sendSummary(source, report, logPath);
        return report.scannedColumns == 0 ? 0 : 1;
    }

    private static ScanReport scan(
            ServerLevel level,
            SectionRuntime runtime,
            int radiusChunks,
            BlockPos center) {
        ScanReport report = new ScanReport();
        report.dimension = level.dimension().location().toString();
        report.radiusChunks = radiusChunks;
        report.centerX = center.getX();
        report.centerZ = center.getZ();
        report.minY = level.getMinBuildHeight();

        List<Long> chunkKeys = new ArrayList<>(runtime.getLoadedChunkKeys());
        chunkKeys.sort(Long::compare);
        report.loadedMaxYChunks = chunkKeys.size();

        int centerChunkX = SectionPos.blockToSectionCoord(center.getX());
        int centerChunkZ = SectionPos.blockToSectionCoord(center.getZ());
        LayerLightEventListener skyListener = level.getLightEngine().getLayerListener(LightLayer.SKY);

        for (long chunkKey : chunkKeys) {
            int chunkX = ChunkPos.getX(chunkKey);
            int chunkZ = ChunkPos.getZ(chunkKey);
            if (radiusChunks >= 0
                    && (Math.abs(chunkX - centerChunkX) > radiusChunks
                            || Math.abs(chunkZ - centerChunkZ) > radiusChunks)) {
                continue;
            }

            ColumnStore column = runtime.getColumnStore(chunkKey);
            if (column == null) {
                continue;
            }

            LevelChunk chunk = column.getChunk();
            if (chunk == null || chunk.getLevel() != level) {
                continue;
            }

            if (!(((ChunkAccessAccessor) chunk).maxy$getSkyLightSources() instanceof SectionSkyLightSources sources)) {
                report.chunksWithoutShadow++;
                continue;
            }

            report.scannedChunks++;
            scanChunk(level, runtime, skyListener, chunk, sources, report);
        }

        markAdjacency(report);
        return report;
    }

    private static void scanChunk(
            ServerLevel level,
            SectionRuntime runtime,
            LayerLightEventListener skyListener,
            LevelChunk chunk,
            SectionSkyLightSources sources,
            ScanReport report) {
        int minSection = chunk.getMinSection();
        int maxSection = chunk.getMaxSection();
        int sectionCount = maxSection - minSection;
        SectionView[] views = new SectionView[sectionCount];
        int highestLoadedSectionY = Integer.MIN_VALUE;

        for (int sectionY = minSection; sectionY < maxSection; sectionY++) {
            int index = sectionY - minSection;
            LevelChunkSection section = sectionAt(chunk, sectionY);
            long sectionPos = SectionPos.asLong(chunk.getPos().x, sectionY, chunk.getPos().z);
            SectionHolder holder = runtime.getSectionHolder(sectionPos);
            FullSectionStatus status = holder == null ? null : holder.getFullStatus();
            SectionData data = runtime.getStore().get(sectionPos);
            boolean holderLoaded = status != null && status.isLoaded();
            boolean materialized = runtime.isSectionLoaded(sectionPos);
            boolean active = runtime.isActive(sectionPos);
            boolean blockTicking = runtime.isBlockTicking(sectionPos);
            boolean sectionNonAir = section != null && !section.hasOnlyAir();
            boolean loadedForColumn = holderLoaded || sectionNonAir;
            DataLayer skyLayer = loadedForColumn ? skyListener.getDataLayerData(SectionPos.of(sectionPos)) : null;

            views[index] = new SectionView(
                    sectionY,
                    section,
                    holderLoaded,
                    status,
                    active,
                    blockTicking,
                    materialized,
                    data != null,
                    data != null && data.hasSkyLight(),
                    data != null && data.hasBlockLight(),
                    sectionNonAir,
                    loadedForColumn,
                    skyLayer);

            if (loadedForColumn) {
                report.scannedSections++;
                highestLoadedSectionY = sectionY;
                if (holderLoaded && sectionNonAir && skyLayer == null) {
                    report.missingSkyLayerSections++;
                }
            }
        }

        if (highestLoadedSectionY == Integer.MIN_VALUE) {
            return;
        }

        report.scannedColumns += 16 * 16;
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                probeColumn(
                        level,
                        chunk,
                        views,
                        sources,
                        report,
                        highestLoadedSectionY,
                        minSection,
                        baseX + localX,
                        baseZ + localZ,
                        localX,
                        localZ);
            }
        }
    }

    private static void probeColumn(
            ServerLevel level,
            LevelChunk chunk,
            SectionView[] views,
            SectionSkyLightSources sources,
            ScanReport report,
            int highestLoadedSectionY,
            int minSection,
            int worldX,
            int worldZ,
            int localX,
            int localZ) {
        ColumnProbe probe = computeProbe(level, views, highestLoadedSectionY, minSection, worldX, worldZ, localX, localZ);
        int sourceY = sources.getLowestSourceY(localX, localZ);
        int highestLoaded = sources.getHighestLoadedSectionY();
        boolean sourceMismatch = sourceY != probe.expectedSourceY;
        if (sourceY > probe.minY) {
            report.columnsWithSource++;
        }

        SkyHit stale = findSkyFifteenBelowRoof(level, views, minSection, worldX, worldZ, localX, localZ, probe);
        if (sourceMismatch) {
            report.sourceMismatchColumns++;
        }

        if (!sourceMismatch && stale == null) {
            return;
        }

        int sampleY = stale != null ? stale.y : sampleYForProbe(probe);
        int sampleSectionY = SectionPos.blockToSectionCoord(sampleY);
        SectionView sampleView = sampleView(views, minSection, sampleSectionY);
        BlockHit floor = stale != null
                ? findFloorBelow(level, views, minSection, worldX, worldZ, localX, localZ, sampleY)
                : null;
        int floorY = floor == null ? Integer.MIN_VALUE : floor.y;
        boolean narrowCave = stale != null
                && floor != null
                && stale.roofY - floorY <= 5;

        Sample sample = new Sample(
                worldX,
                sampleY,
                worldZ,
                sampleSectionY,
                localX,
                localY(sampleY),
                localZ,
                chunk.getPos().x,
                chunk.getPos().z,
                sampleView,
                sourceY,
                probe.expectedSourceY,
                highestLoaded,
                probe.highestOccludingY,
                probe.highestNonAirY,
                probe.occludingBlock,
                probe.highestNonAirBlock,
                floorY,
                floor == null ? "none" : floor.block,
                stale,
                sourceMismatch,
                narrowCave);
        report.addSample(sample);
    }

    private static ColumnProbe computeProbe(
            ServerLevel level,
            SectionView[] views,
            int highestLoadedSectionY,
            int minSection,
            int worldX,
            int worldZ,
            int localX,
            int localZ) {
        int minY = level.getMinBuildHeight() - 1;
        int expectedSourceY = minY;
        int highestOccludingY = Integer.MIN_VALUE;
        int highestNonAirY = Integer.MIN_VALUE;
        String occludingBlock = "none";
        String highestNonAirBlock = "none";
        BlockState aboveState = AIR;

        for (int sectionY = highestLoadedSectionY; sectionY >= minSection; sectionY--) {
            SectionView view = view(views, minSection, sectionY);
            LevelChunkSection section = view == null ? null : view.section;
            if (view == null || !view.loadedForColumn || section == null || section.hasOnlyAir()) {
                aboveState = AIR;
                continue;
            }

            int baseY = SectionPos.sectionToBlockCoord(sectionY);
            for (int localY = 15; localY >= 0; localY--) {
                BlockState state = section.getBlockState(localX, localY, localZ);
                int y = baseY + localY;
                if (!state.isAir() && y > highestNonAirY) {
                    highestNonAirY = y;
                    highestNonAirBlock = blockName(state);
                }

                BlockPos pos = new BlockPos(worldX, y, worldZ);
                BlockPos abovePos = pos.above();
                if (isEdgeOccluded(level, abovePos, aboveState, pos, state)) {
                    expectedSourceY = y + 1;
                    highestOccludingY = y;
                    occludingBlock = blockName(state);
                    return new ColumnProbe(
                            minY,
                            expectedSourceY,
                            highestOccludingY,
                            highestNonAirY,
                            occludingBlock,
                            highestNonAirBlock);
                }

                aboveState = state;
            }
        }

        return new ColumnProbe(
                minY,
                expectedSourceY,
                highestOccludingY,
                highestNonAirY,
                occludingBlock,
                highestNonAirBlock);
    }

    @Nullable
    private static SkyHit findSkyFifteenBelowRoof(
            ServerLevel level,
            SectionView[] views,
            int minSection,
            int worldX,
            int worldZ,
            int localX,
            int localZ,
            ColumnProbe probe) {
        if (probe.highestOccludingY == Integer.MIN_VALUE) {
            return null;
        }

        int topY = probe.highestOccludingY - 1;
        int bottomSectionY = SectionPos.blockToSectionCoord(level.getMinBuildHeight());
        for (int sectionY = SectionPos.blockToSectionCoord(topY); sectionY >= bottomSectionY; sectionY--) {
            SectionView view = view(views, minSection, sectionY);
            LevelChunkSection section = view == null ? null : view.section;
            if (view == null || !view.loadedForColumn || section == null || section.hasOnlyAir()) {
                continue;
            }

            int baseY = SectionPos.sectionToBlockCoord(sectionY);
            int startLocalY = sectionY == SectionPos.blockToSectionCoord(topY) ? (topY & 15) : 15;
            for (int localY = startLocalY; localY >= 0; localY--) {
                int y = baseY + localY;
                if (y >= probe.highestOccludingY) {
                    continue;
                }

                int nibble = view.skyLayer == null ? -1 : view.skyLayer.get(localX, localY, localZ);
                if (nibble != 15) {
                    continue;
                }

                BlockPos pos = new BlockPos(worldX, y, worldZ);
                int brightness = level.getBrightness(LightLayer.SKY, pos);
                return new SkyHit(y, probe.highestOccludingY, nibble, brightness, view.skyLayer != null);
            }
        }

        return null;
    }

    @Nullable
    private static BlockHit findFloorBelow(
            ServerLevel level,
            SectionView[] views,
            int minSection,
            int worldX,
            int worldZ,
            int localX,
            int localZ,
            int sampleY) {
        int minY = level.getMinBuildHeight();
        for (int y = sampleY - 1; y >= Math.max(minY, sampleY - 5); y--) {
            SectionView view = view(views, minSection, SectionPos.blockToSectionCoord(y));
            LevelChunkSection section = view == null ? null : view.section;
            if (view == null || !view.loadedForColumn || section == null) {
                continue;
            }

            BlockState state = section.getBlockState(localX, y & 15, localZ);
            if (!state.isAir()) {
                return new BlockHit(y, blockName(state));
            }
        }

        return null;
    }

    private static String blockName(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static boolean isFoliageOrFluid(String block) {
        return block.contains("leaves")
                || block.contains("log")
                || block.contains("wood")
                || block.contains("water")
                || block.contains("lava");
    }

    private static void markAdjacency(ScanReport report) {
        for (Sample sample : report.samples) {
            int adjacent = adjacentSuspicious(report.suspiciousColumnKeys, sample.x, sample.z);
            sample.adjacentSuspiciousColumns = adjacent;
            sample.narrowCaveCluster = sample.narrowCave || adjacent >= NARROW_NEIGHBOR_THRESHOLD;
        }

        for (ColumnKey key : report.suspiciousColumnKeys) {
            if (adjacentSuspicious(report.suspiciousColumnKeys, key.x, key.z) >= NARROW_NEIGHBOR_THRESHOLD) {
                report.narrowCaveSamples++;
            }
        }
    }

    private static int adjacentSuspicious(Set<ColumnKey> columns, int x, int z) {
        int adjacent = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }

                if (columns.contains(new ColumnKey(x + dx, z + dz))) {
                    adjacent++;
                }
            }
        }

        return adjacent;
    }

    private static Path writeReport(CommandSourceStack source, ScanReport report) {
        Path logs = source.getServer().getServerDirectory().resolve("logs");
        Path path = logs.resolve("maxy-lightscan.log");
        List<String> lines = report.toLines();
        try {
            Files.createDirectories(logs);
            Files.write(path, lines, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            MaxYMod.LOGGER.warn("MaxY lightscan failed to write {}", path, exception);
        }

        for (String line : lines) {
            MaxYMod.LOGGER.info("MaxY lightscan {}", line);
        }

        return path;
    }

    private static void sendSummary(CommandSourceStack source, ScanReport report, Path logPath) {
        for (String line : report.summaryLines(logPath)) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
    }

    @Nullable
    private static LevelChunkSection sectionAt(LevelChunk chunk, int sectionY) {
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return null;
        }

        return chunk.getSection(index);
    }

    @Nullable
    private static SectionView view(SectionView[] views, int minSection, int sectionY) {
        int index = sectionY - minSection;
        return index < 0 || index >= views.length ? null : views[index];
    }

    @Nullable
    private static SectionView sampleView(SectionView[] views, int minSection, int sectionY) {
        return view(views, minSection, sectionY);
    }

    private static int sampleYForProbe(ColumnProbe probe) {
        if (probe.highestOccludingY != Integer.MIN_VALUE) {
            return probe.highestOccludingY;
        }

        if (probe.highestNonAirY != Integer.MIN_VALUE) {
            return probe.highestNonAirY;
        }

        return probe.minY;
    }

    private static int localY(int y) {
        return y & 15;
    }

    private static boolean isEdgeOccluded(
            ServerLevel level,
            BlockPos abovePos,
            BlockState aboveState,
            BlockPos statePos,
            BlockState state) {
        if (state.getLightBlock(level, statePos) != 0) {
            return true;
        }

        VoxelShape aboveShape = LightEngine.getOcclusionShape(level, abovePos, aboveState, Direction.DOWN);
        VoxelShape stateShape = LightEngine.getOcclusionShape(level, statePos, state, Direction.UP);
        return Shapes.faceShapeOccludes(aboveShape, stateShape);
    }

    private static final class SectionView {
        private final int sectionY;
        private final LevelChunkSection section;
        private final boolean holderLoaded;
        private final FullSectionStatus status;
        private final boolean active;
        private final boolean blockTicking;
        private final boolean materialized;
        private final boolean sectionDataPresent;
        private final boolean sectionDataHasSkyLight;
        private final boolean sectionDataHasBlockLight;
        private final boolean sectionNonAir;
        private final boolean loadedForColumn;
        private final DataLayer skyLayer;

        private SectionView(
                int sectionY,
                LevelChunkSection section,
                boolean holderLoaded,
                FullSectionStatus status,
                boolean active,
                boolean blockTicking,
                boolean materialized,
                boolean sectionDataPresent,
                boolean sectionDataHasSkyLight,
                boolean sectionDataHasBlockLight,
                boolean sectionNonAir,
                boolean loadedForColumn,
                DataLayer skyLayer) {
            this.sectionY = sectionY;
            this.section = section;
            this.holderLoaded = holderLoaded;
            this.status = status;
            this.active = active;
            this.blockTicking = blockTicking;
            this.materialized = materialized;
            this.sectionDataPresent = sectionDataPresent;
            this.sectionDataHasSkyLight = sectionDataHasSkyLight;
            this.sectionDataHasBlockLight = sectionDataHasBlockLight;
            this.sectionNonAir = sectionNonAir;
            this.loadedForColumn = loadedForColumn;
            this.skyLayer = skyLayer;
        }
    }

    private static final class ColumnProbe {
        private final int minY;
        private final int expectedSourceY;
        private final int highestOccludingY;
        private final int highestNonAirY;
        private final String occludingBlock;
        private final String highestNonAirBlock;

        private ColumnProbe(
                int minY,
                int expectedSourceY,
                int highestOccludingY,
                int highestNonAirY,
                String occludingBlock,
                String highestNonAirBlock) {
            this.minY = minY;
            this.expectedSourceY = expectedSourceY;
            this.highestOccludingY = highestOccludingY;
            this.highestNonAirY = highestNonAirY;
            this.occludingBlock = occludingBlock;
            this.highestNonAirBlock = highestNonAirBlock;
        }
    }

    private record BlockHit(int y, String block) {
    }

    private static final class SkyHit {
        private final int y;
        private final int roofY;
        private final int nibble;
        private final int brightness;
        private final boolean dataLayerPresent;

        private SkyHit(int y, int roofY, int nibble, int brightness, boolean dataLayerPresent) {
            this.y = y;
            this.roofY = roofY;
            this.nibble = nibble;
            this.brightness = brightness;
            this.dataLayerPresent = dataLayerPresent;
        }
    }

    private record ColumnKey(int x, int z) {
    }

    private static final class Sample {
        private final int x;
        private final int y;
        private final int z;
        private final int sectionY;
        private final int localX;
        private final int localY;
        private final int localZ;
        private final int chunkX;
        private final int chunkZ;
        private final SectionView sectionView;
        private final int sourceY;
        private final int expectedSourceY;
        private final int highestLoadedSectionY;
        private final int highestOccludingY;
        private final int highestNonAirY;
        private final String occludingBlock;
        private final String highestNonAirBlock;
        private final int floorY;
        private final String floorBlock;
        private final SkyHit stale;
        private final boolean sourceMismatch;
        private final boolean narrowCave;
        private int adjacentSuspiciousColumns;
        private boolean narrowCaveCluster;

        private Sample(
                int x,
                int y,
                int z,
                int sectionY,
                int localX,
                int localY,
                int localZ,
                int chunkX,
                int chunkZ,
                SectionView sectionView,
                int sourceY,
                int expectedSourceY,
                int highestLoadedSectionY,
                int highestOccludingY,
                int highestNonAirY,
                String occludingBlock,
                String highestNonAirBlock,
                int floorY,
                String floorBlock,
                SkyHit stale,
                boolean sourceMismatch,
                boolean narrowCave) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.sectionY = sectionY;
            this.localX = localX;
            this.localY = localY;
            this.localZ = localZ;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.sectionView = sectionView;
            this.sourceY = sourceY;
            this.expectedSourceY = expectedSourceY;
            this.highestLoadedSectionY = highestLoadedSectionY;
            this.highestOccludingY = highestOccludingY;
            this.highestNonAirY = highestNonAirY;
            this.occludingBlock = occludingBlock;
            this.highestNonAirBlock = highestNonAirBlock;
            this.floorY = floorY;
            this.floorBlock = floorBlock;
            this.stale = stale;
            this.sourceMismatch = sourceMismatch;
            this.narrowCave = narrowCave;
        }

        private String categories() {
            List<String> categories = new ArrayList<>();
            if (this.sourceMismatch) {
                categories.add("SOURCE_Y_MISMATCH");
            }
            if (this.stale != null) {
                categories.add("SKY15_BELOW_LOADED_OCCLUSION");
            }
            if (this.stale != null && !this.stale.dataLayerPresent) {
                categories.add("SKY_LAYER_MISSING");
            }
            if (this.stale != null && this.stale.nibble != this.stale.brightness) {
                categories.add("NIBBLE_VS_BRIGHTNESS");
            }
            if (this.narrowCaveCluster) {
                categories.add("NARROW_CAVE_CLUSTER");
            }

            return String.join(",", categories);
        }

        private String describe(String dimension) {
            FullSectionStatus status = this.sectionView == null ? null : this.sectionView.status;
            String holder = status == null ? "none" : status.name();
            boolean active = this.sectionView != null && this.sectionView.active;
            boolean blockTicking = this.sectionView != null && this.sectionView.blockTicking;
            boolean materialized = this.sectionView != null && this.sectionView.materialized;
            boolean sectionNonAir = this.sectionView != null && this.sectionView.sectionNonAir;
            boolean dataPresent = this.sectionView != null && this.sectionView.sectionDataPresent;
            boolean dataSky = this.sectionView != null && this.sectionView.sectionDataHasSkyLight;
            boolean dataBlock = this.sectionView != null && this.sectionView.sectionDataHasBlockLight;
            boolean skyLayerPresent = this.sectionView != null && this.sectionView.skyLayer != null;
            int nibble = this.stale == null ? -1 : this.stale.nibble;
            int brightness = this.stale == null ? -1 : this.stale.brightness;

            return "dim=" + dimension
                    + " pos=(" + this.x + "," + this.y + "," + this.z + ")"
                    + " section=(" + (this.x >> 4) + "," + this.sectionY + "," + (this.z >> 4) + ")"
                    + " chunk=(" + this.chunkX + "," + this.chunkZ + ")"
                    + " local=(" + this.localX + "," + this.localY + "," + this.localZ + ")"
                    + " holder=" + holder
                    + " active=" + active
                    + " blockTicking=" + blockTicking
                    + " materialized=" + materialized
                    + " sectionNonAir=" + sectionNonAir
                    + " sectionData=" + (dataPresent ? "present" : "absent")
                    + " dataSky=" + dataSky
                    + " dataBlock=" + dataBlock
                    + " sourceY=" + this.sourceY
                    + " expectedSourceY=" + this.expectedSourceY
                    + " highestLoadedSectionY=" + this.highestLoadedSectionY
                    + " highestOccludingY=" + this.highestOccludingY
                    + " occludingBlock=" + this.occludingBlock
                    + " highestNonAirY=" + this.highestNonAirY
                    + " highestNonAirBlock=" + this.highestNonAirBlock
                    + " floorY=" + this.floorY
                    + " floorBlock=" + this.floorBlock
                    + " skyLayer=" + (skyLayerPresent ? "present" : "missing")
                    + " nibble=" + nibble
                    + " brightness=" + brightness
                    + " adjacentSuspicious=" + this.adjacentSuspiciousColumns
                    + " narrow=" + this.narrowCaveCluster
                    + " categories=[" + this.categories() + "]";
        }
    }

    private static final class ScanReport {
        private String dimension = "";
        private int radiusChunks = -1;
        private int centerX;
        private int centerZ;
        private int minY;
        private int loadedMaxYChunks;
        private int scannedChunks;
        private int chunksWithoutShadow;
        private int scannedSections;
        private int scannedColumns;
        private int missingSkyLayerSections;
        private int columnsWithSource;
        private int sourceMismatchColumns;
        private int narrowCaveSamples;
        private final List<Sample> samples = new ArrayList<>();
        private final Set<ColumnKey> suspiciousColumnKeys = new HashSet<>();
        private int suspiciousColumns;
        private int staleSkyColumns;
        private int staleSkyWithSourceMismatchColumns;
        private int samplesTruncated;

        private void addSample(Sample sample) {
            this.suspiciousColumns++;
            this.suspiciousColumnKeys.add(new ColumnKey(sample.x, sample.z));
            if (sample.stale != null) {
                this.staleSkyColumns++;
            }
            if (sample.stale != null && sample.sourceMismatch) {
                this.staleSkyWithSourceMismatchColumns++;
            }

            if (this.samples.size() >= MAX_SUSPICIOUS_SAMPLES) {
                this.samplesTruncated++;
                return;
            }

            this.samples.add(sample);
        }

        private List<Sample> topSamples() {
            List<Sample> sorted = new ArrayList<>(this.samples);
            sorted.sort(Comparator
                    .comparingInt((Sample sample) -> sample.stale != null ? 0 : 1)
                    .thenComparingInt(sample -> sample.narrowCave ? 0 : 1)
                    .thenComparingInt(sample -> isFoliageOrFluid(sample.occludingBlock) ? 1 : 0)
                    .thenComparingInt(sample -> sample.sourceMismatch ? 0 : 1)
                    .thenComparingInt(sample -> sample.narrowCaveCluster ? 0 : 1)
                    .thenComparingInt(sample -> sample.stale != null ? -sample.stale.roofY : 0)
                    .thenComparingInt(sample -> sample.x)
                    .thenComparingInt(sample -> sample.z));
            return sorted.size() <= TOP_SAMPLES ? sorted : sorted.subList(0, TOP_SAMPLES);
        }

        private List<Sample> topSourceMismatches() {
            List<Sample> sorted = new ArrayList<>();
            for (Sample sample : this.samples) {
                if (sample.sourceMismatch) {
                    sorted.add(sample);
                }
            }

            sorted.sort(Comparator
                    .comparingInt((Sample sample) -> sample.stale != null ? 0 : 1)
                    .thenComparingInt(sample -> sample.narrowCave ? 0 : 1)
                    .thenComparingInt(sample -> isFoliageOrFluid(sample.occludingBlock) ? 1 : 0)
                    .thenComparingInt(sample -> sample.x)
                    .thenComparingInt(sample -> sample.z));
            return sorted.size() <= 5 ? sorted : sorted.subList(0, 5);
        }

        private String verdict() {
            if (this.scannedColumns == 0) {
                return "NO_LOADED_COLUMNS";
            }
            if (this.scannedSections == 0) {
                return "NO_LOADED_SECTIONS";
            }
            if (this.suspiciousColumns == 0) {
                return "NOT_REPRODUCED_IN_SCANNED_RANGE";
            }
            if (this.staleSkyColumns > 0 && this.sourceMismatchColumns > 0) {
                return "MIXED_SOURCE_Y_AND_DATALAYER_DESYNC";
            }
            if (this.staleSkyColumns > 0) {
                return "DATALAYER_DESYNC_WITH_LOADED_BLOCK_MODEL";
            }
            return "SOURCE_Y_MODEL_MISMATCH_ONLY";
        }

        private List<String> summaryLines(Path logPath) {
            List<String> lines = new ArrayList<>();
            lines.add("MaxY lightscan: " + this.verdict());
            lines.add("  scope dimension=" + this.dimension
                    + " range=" + this.range()
                    + " center=(" + this.centerX + "," + this.centerZ + ")"
                    + " minBuildHeight=" + this.minY);
            lines.add("  chunks loadedMaxY=" + this.loadedMaxYChunks
                    + " scanned=" + this.scannedChunks
                    + " withoutShadow=" + this.chunksWithoutShadow);
            lines.add("  sections scanned=" + this.scannedSections
                    + " columns scanned=" + this.scannedColumns
                    + " columnsWithSource=" + this.columnsWithSource);
            lines.add("  suspiciousColumns=" + this.suspiciousColumns
                    + " sourceY_mismatch=" + this.sourceMismatchColumns
                    + " sky15_under_loaded_occlusion=" + this.staleSkyColumns
                    + " sky15_plus_sourceY_mismatch=" + this.staleSkyWithSourceMismatchColumns
                    + " narrowCave=" + this.narrowCaveSamples
                    + " missingSkyLayerSections=" + this.missingSkyLayerSections);
            lines.add("  log=" + logPath.toAbsolutePath());
            if (this.samplesTruncated > 0) {
                lines.add("  samplesTruncated=" + this.samplesTruncated
                        + " (only first " + MAX_SUSPICIOUS_SAMPLES + " kept)");
            }

            return lines;
        }

        private List<String> toLines() {
            List<String> lines = new ArrayList<>(this.summaryLines(Path.of("logs/maxy-lightscan.log")));
            lines.add("");
            lines.add("Top suspicious samples (max " + TOP_SAMPLES + "):");
            int index = 1;
            for (Sample sample : this.topSamples()) {
                lines.add("[" + index++ + "] " + sample.describe(this.dimension));
            }

            if (this.samples.isEmpty()) {
                lines.add("(none)");
            }

            lines.add("");
            lines.add("Top sourceY mismatch samples (max 5):");
            List<Sample> sourceMismatches = this.topSourceMismatches();
            index = 1;
            for (Sample sample : sourceMismatches) {
                lines.add("[" + index++ + "] " + sample.describe(this.dimension));
            }

            if (sourceMismatches.isEmpty()) {
                lines.add("(none)");
            }

            lines.add("");
            lines.add("Interpretation:");
            lines.add("  SOURCE_Y_MISMATCH: SectionSkyLightSources sourceY differs from the source");
            lines.add("    recomputed from loaded LevelChunkSection blocks in this column.");
            lines.add("  SKY15_BELOW_LOADED_OCCLUSION: stored sky nibble is 15 at a position below a");
            lines.add("    loaded occluding block, i.e. the DataLayer still carries direct-sky 15.");
            lines.add("  This scan is read-only: no chunk loading, block writes or light queueing.");
            return lines;
        }

        private String range() {
            return this.radiusChunks < 0
                    ? "all loaded MaxY columns"
                    : this.radiusChunks + " chunks (chebyshev)";
        }
    }
}
