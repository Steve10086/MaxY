package com.maxy.gametest;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

import com.maxy.section.generation.VanillaSectionFinalStateSource;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

final class VanillaSectionFinalStateFixtures {
    private VanillaSectionFinalStateFixtures() {
    }

    static CompleteRegion completeRegion(
            ChunkPos target,
            int minSection,
            int maxSection,
            int targetSectionY) {
        return new CompleteRegion(target, minSection, maxSection, targetSectionY, 2);
    }

    static CompleteRegion completeRegion(
            ChunkPos target,
            int minSection,
            int maxSection,
            int targetSectionY,
            int horizontalRadius) {
        return new CompleteRegion(target, minSection, maxSection, targetSectionY, horizontalRadius);
    }

    static final class CompleteRegion implements VanillaSectionFinalStateSource {
        private final ChunkPos target;
        private final int minSection;
        private final int maxSection;
        private final int targetSectionY;
        private final int horizontalRadius;
        private final Set<Long> missingColumns = new HashSet<>();
        private final Set<Long> missingSections = new HashSet<>();
        private final Set<Long> missingBlocks = new HashSet<>();
        private final Map<Long, BlockState> overrides = new HashMap<>();
        private int blockReads;

        private CompleteRegion(
                ChunkPos target,
                int minSection,
                int maxSection,
                int targetSectionY,
                int horizontalRadius) {
            this.target = target;
            this.minSection = minSection;
            this.maxSection = maxSection;
            this.targetSectionY = targetSectionY;
            this.horizontalRadius = horizontalRadius;
        }

        CompleteRegion withoutColumn(ChunkPos pos) {
            this.missingColumns.add(pos.toLong());
            return this;
        }

        CompleteRegion withoutSection(SectionPos pos) {
            this.missingSections.add(pos.asLong());
            return this;
        }

        CompleteRegion withoutBlock(BlockPos pos) {
            this.missingBlocks.add(pos.asLong());
            return this;
        }

        CompleteRegion withBlock(BlockPos pos, BlockState state) {
            this.overrides.put(pos.asLong(), state);
            return this;
        }

        int blockReads() {
            return this.blockReads;
        }

        @Override
        @Nullable
        public BlockState getBlockState(int blockX, int blockY, int blockZ) {
            BlockPos pos = new BlockPos(blockX, blockY, blockZ);
            ChunkPos column = new ChunkPos(
                    SectionPos.blockToSectionCoord(blockX),
                    SectionPos.blockToSectionCoord(blockZ));
            if (!this.inRegion(column) || this.missingColumns.contains(column.toLong())) {
                return null;
            }
            if (column.equals(this.target)
                    && SectionPos.blockToSectionCoord(blockY) == this.targetSectionY) {
                return null;
            }
            if (this.missingBlocks.contains(pos.asLong())) {
                return null;
            }

            this.blockReads++;
            BlockState override = this.overrides.get(pos.asLong());
            return override != null ? override : Blocks.STONE.defaultBlockState();
        }

        @Override
        public boolean hasFinalColumn(ChunkPos chunkPos) {
            return this.inRegion(chunkPos) && !this.missingColumns.contains(chunkPos.toLong());
        }

        @Override
        public boolean hasFinalSection(SectionPos sectionPos) {
            if (!this.hasFinalColumn(sectionPos.chunk())
                    || sectionPos.y() < this.minSection
                    || sectionPos.y() >= this.maxSection) {
                return false;
            }
            if (sectionPos.x() == this.target.x
                    && sectionPos.z() == this.target.z
                    && sectionPos.y() == this.targetSectionY) {
                return false;
            }
            return !this.missingSections.contains(sectionPos.asLong());
        }

        private boolean inRegion(ChunkPos pos) {
            return Math.abs(pos.x - this.target.x) <= this.horizontalRadius
                    && Math.abs(pos.z - this.target.z) <= this.horizontalRadius;
        }
    }
}
