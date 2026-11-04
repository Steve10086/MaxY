package com.maxy.section;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LevelLightEngine;

public final class VanillaSectionLightAdapter implements SectionLightLifecycle {
    private static final int SECTION_SIZE = 16;

    private final ServerLevel level;
    private final LevelLightEngine lightEngine;
    private final Set<Long> dirtyColumns = new LinkedHashSet<>();
    private final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

    public VanillaSectionLightAdapter(ServerLevel level) {
        this.level = level;
        this.lightEngine = level.getLightEngine();
    }

    @Override
    public void onSectionUnloading(long pos, LevelChunk chunk, LevelChunkSection section) {
    }

    @Override
    public void onSectionUnloaded(long pos, LevelChunk chunk) {
        SectionPos sectionPos = SectionPos.of(pos);
        DataLayer layer = this.lightEngine.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
        this.lightEngine.queueSectionData(LightLayer.BLOCK, sectionPos, null);
        this.checkNeighborBoundaries(sectionPos, layer);
        ((SectionLightEngineAccess) (Object) this.lightEngine).maxy$disableSection(sectionPos);
        this.dirtyColumns.add(chunk.getPos().toLong());
    }

    @Override
    public void onSectionLoaded(long pos, LevelChunk chunk, LevelChunkSection section) {
        SectionPos sectionPos = SectionPos.of(pos);
        this.lightEngine.updateSectionStatus(sectionPos, section == null || section.hasOnlyAir());
        ((SectionLightEngineAccess) (Object) this.lightEngine).maxy$enableSection(sectionPos);
        if (section != null && !section.hasOnlyAir()) {
            this.checkBlockSources(pos, section);
        }

        DataLayer layer = this.lightEngine.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
        this.checkNeighborBoundaries(sectionPos, layer);
        this.dirtyColumns.add(chunk.getPos().toLong());
    }

    @Override
    public void resetSkySection(long pos, boolean keepData) {
        if (!this.level.dimensionType().hasSkyLight()) {
            return;
        }

        ((SectionLightEngineAccess) (Object) this.lightEngine)
                .maxy$resetSkySection(SectionPos.of(pos), keepData);
    }

    @Override
    public void rebuildSkyLight(ChunkPos chunkPos) {
        if (!this.level.dimensionType().hasSkyLight()) {
            return;
        }

        ((SectionLightEngineAccess) (Object) this.lightEngine).maxy$propagateSkyLightSources(chunkPos);
    }

    @Override
    public void tick(int budget) {
        if (budget <= 0 || this.dirtyColumns.isEmpty()) {
            return;
        }

        int processed = 0;
        Iterator<Long> iterator = this.dirtyColumns.iterator();
        while (processed < budget && iterator.hasNext()) {
            long chunkKey = iterator.next();
            iterator.remove();
            this.lightEngine.propagateLightSources(new ChunkPos(chunkKey));
            processed++;
        }
    }

    @Override
    public void clear() {
        this.dirtyColumns.clear();
    }

    private void checkBlockSources(long pos, LevelChunkSection section) {
        if (section == null || section.hasOnlyAir()) {
            return;
        }

        int baseX = SectionPos.sectionToBlockCoord(SectionPos.x(pos));
        int baseY = SectionPos.sectionToBlockCoord(SectionPos.y(pos));
        int baseZ = SectionPos.sectionToBlockCoord(SectionPos.z(pos));
        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (state.isAir()) {
                        continue;
                    }

                    this.mutablePos.set(baseX + x, baseY + y, baseZ + z);
                    if (state.getLightEmission(this.level, this.mutablePos) > 0) {
                        this.checkBlock(this.mutablePos);
                    }
                }
            }
        }
    }

    private void checkNeighborBoundaries(SectionPos sectionPos, DataLayer layer) {
        if (layer == null) {
            return;
        }

        int baseX = sectionPos.minBlockX();
        int baseY = sectionPos.minBlockY();
        int baseZ = sectionPos.minBlockZ();
        int maxLocal = SECTION_SIZE - 1;
        for (int y = 0; y < SECTION_SIZE; y++) {
            for (int z = 0; z < SECTION_SIZE; z++) {
                for (int x = 0; x < SECTION_SIZE; x++) {
                    if (layer.get(x, y, z) <= 0) {
                        continue;
                    }

                    if (x == 0) {
                        this.checkBlock(baseX - 1, baseY + y, baseZ + z);
                    }

                    if (x == maxLocal) {
                        this.checkBlock(baseX + SECTION_SIZE, baseY + y, baseZ + z);
                    }

                    if (y == 0) {
                        this.checkBlock(baseX + x, baseY - 1, baseZ + z);
                    }

                    if (y == maxLocal) {
                        this.checkBlock(baseX + x, baseY + SECTION_SIZE, baseZ + z);
                    }

                    if (z == 0) {
                        this.checkBlock(baseX + x, baseY + y, baseZ - 1);
                    }

                    if (z == maxLocal) {
                        this.checkBlock(baseX + x, baseY + y, baseZ + SECTION_SIZE);
                    }
                }
            }
        }
    }

    private void checkBlock(BlockPos pos) {
        ((SectionLightEngineAccess) (Object) this.lightEngine).maxy$checkBlock(pos.immutable());
    }

    private void checkBlock(int x, int y, int z) {
        this.checkBlock(this.mutablePos.set(x, y, z));
    }
}
