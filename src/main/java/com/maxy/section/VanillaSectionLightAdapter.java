package com.maxy.section;

import java.util.function.LongPredicate;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LevelLightEngine;

public final class VanillaSectionLightAdapter implements SectionLightLifecycle {
    private static final int SECTION_SIZE = 16;
    private static final Predicate<BlockState> MAY_EMIT_LIGHT =
            state -> state.getLightEmission() > 0 || state.hasDynamicLightEmission();

    private final ServerLevel level;
    private final LevelLightEngine lightEngine;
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
        // MaxY's enable and disable run ahead of vanilla's light queue. A "has blocks" status still waiting there (from
        // the load or a block change) would be applied after the disable and keep the unloaded section's layer for good,
        // so an "empty" status is queued behind it.
        this.lightEngine.updateSectionStatus(sectionPos, true);
    }

    @Override
    public void onSectionLoaded(long pos, LevelChunk chunk, LevelChunkSection section) {
        this.onSectionLoaded(pos, chunk, section, null, null);
    }

    @Override
    public void onSectionLoaded(
            long pos,
            LevelChunk chunk,
            LevelChunkSection section,
            @Nullable byte[] restoredBlockLight,
            @Nullable LongPredicate isNeighborLoaded) {
        SectionPos sectionPos = SectionPos.of(pos);
        this.lightEngine.updateSectionStatus(sectionPos, section == null || section.hasOnlyAir());
        ((SectionLightEngineAccess) (Object) this.lightEngine).maxy$enableSection(sectionPos);
        if (restoredBlockLight != null && restoredBlockLight.length == DataLayer.SIZE) {
            // Interior block light was restored verbatim from storage: skip the 4096-block emitter
            // scan and only queue PRE_UPDATE checks on our own face blocks that carry light > 1
            // (so they run after queueSectionData and propagate into any adjacent section).
            this.checkRestoredFaceBoundaries(sectionPos, restoredBlockLight);
            return;
        }
        if (section != null && !section.hasOnlyAir()) {
            this.checkBlockSources(pos, section);
        }

        DataLayer layer = this.lightEngine.getLayerListener(LightLayer.BLOCK).getDataLayerData(sectionPos);
        this.checkNeighborBoundaries(sectionPos, layer);
    }

    @Override
    public void tick(int budget) {
    }

    @Override
    public void clear() {
    }

    private void checkBlockSources(long pos, LevelChunkSection section) {
        if (section == null || section.hasOnlyAir() || !section.maybeHas(MAY_EMIT_LIGHT)) {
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

    private void checkRestoredFaceBoundaries(SectionPos sectionPos, byte[] data) {
        boolean anyNonZero = false;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != 0) {
                anyNonZero = true;
                break;
            }
        }
        if (!anyNonZero) {
            return;
        }

        DataLayer layer = new DataLayer(data);
        int baseX = sectionPos.minBlockX();
        int baseY = sectionPos.minBlockY();
        int baseZ = sectionPos.minBlockZ();
        int maxLocal = SECTION_SIZE - 1;

        // Queue via vanilla lightEngine.checkBlock (PRE_UPDATE) so it executes strictly AFTER the
        // restored DataLayer from queueSectionData is installed and after all same-tick sections
        // are enabled. Check our own face blocks (avoiding corner/edge duplicates via bounds).
        for (int y = 0; y < SECTION_SIZE; y++) {
            int wy = baseY + y;
            for (int z = 0; z < SECTION_SIZE; z++) {
                int wz = baseZ + z;
                if (layer.get(0, y, z) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(baseX, wy, wz));
                }
                if (layer.get(maxLocal, y, z) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(baseX + maxLocal, wy, wz));
                }
            }
        }
        for (int z = 0; z < SECTION_SIZE; z++) {
            int wz = baseZ + z;
            for (int x = 1; x < maxLocal; x++) {
                int wx = baseX + x;
                if (layer.get(x, 0, z) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(wx, baseY, wz));
                }
                if (layer.get(x, maxLocal, z) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(wx, baseY + maxLocal, wz));
                }
            }
        }
        for (int y = 1; y < maxLocal; y++) {
            int wy = baseY + y;
            for (int x = 1; x < maxLocal; x++) {
                int wx = baseX + x;
                if (layer.get(x, y, 0) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(wx, wy, baseZ));
                }
                if (layer.get(x, y, maxLocal) > 1) {
                    this.lightEngine.checkBlock(new BlockPos(wx, wy, baseZ + maxLocal));
                }
            }
        }
    }

    private void checkNeighborBoundaries(SectionPos sectionPos, DataLayer layer) {
        if (layer == null || layer.isEmpty()) {
            return;
        }

        int baseX = sectionPos.minBlockX();
        int baseY = sectionPos.minBlockY();
        int baseZ = sectionPos.minBlockZ();
        int maxLocal = SECTION_SIZE - 1;

        // X = 0 and X = 15 faces
        for (int y = 0; y < SECTION_SIZE; y++) {
            int wy = baseY + y;
            for (int z = 0; z < SECTION_SIZE; z++) {
                int wz = baseZ + z;
                if (layer.get(0, y, z) > 0) {
                    this.checkBlock(baseX - 1, wy, wz);
                }
                if (layer.get(maxLocal, y, z) > 0) {
                    this.checkBlock(baseX + SECTION_SIZE, wy, wz);
                }
            }
        }

        // Y = 0 and Y = 15 faces
        for (int z = 0; z < SECTION_SIZE; z++) {
            int wz = baseZ + z;
            for (int x = 0; x < SECTION_SIZE; x++) {
                int wx = baseX + x;
                if (layer.get(x, 0, z) > 0) {
                    this.checkBlock(wx, baseY - 1, wz);
                }
                if (layer.get(x, maxLocal, z) > 0) {
                    this.checkBlock(wx, baseY + SECTION_SIZE, wz);
                }
            }
        }

        // Z = 0 and Z = 15 faces
        for (int y = 0; y < SECTION_SIZE; y++) {
            int wy = baseY + y;
            for (int x = 0; x < SECTION_SIZE; x++) {
                int wx = baseX + x;
                if (layer.get(x, y, 0) > 0) {
                    this.checkBlock(wx, wy, baseZ - 1);
                }
                if (layer.get(x, y, maxLocal) > 0) {
                    this.checkBlock(wx, wy, baseZ + SECTION_SIZE);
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
