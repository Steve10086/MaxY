package com.maxy.section.generation;

import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * Signals that a strict {@code FEATURES} read or preflight cannot be satisfied by actual final
 * section/column state.
 *
 * <p>The exception carries the missing block/section/column dependencies so the session and
 * pipeline result can report why the stage was deferred. It is an internal dependency signal, not a
 * programming error; the feature stage converts it into an explicit deferral.</p>
 */
public final class VanillaSectionFeatureDependencyException extends RuntimeException {
    private final String reason;
    private final List<BlockPos> missingBlocks;
    private final List<SectionPos> missingSections;
    private final List<ChunkPos> missingColumns;

    private VanillaSectionFeatureDependencyException(
            String reason,
            List<BlockPos> missingBlocks,
            List<SectionPos> missingSections,
            List<ChunkPos> missingColumns) {
        super(buildMessage(reason, missingBlocks, missingSections, missingColumns));
        this.reason = Objects.requireNonNull(reason, "reason");
        this.missingBlocks = List.copyOf(missingBlocks);
        this.missingSections = List.copyOf(missingSections);
        this.missingColumns = List.copyOf(missingColumns);
    }

    public static VanillaSectionFeatureDependencyException forBlock(BlockPos blockPos, String reason) {
        Objects.requireNonNull(blockPos, "blockPos");
        return new VanillaSectionFeatureDependencyException(
                reason,
                List.of(blockPos.immutable()),
                List.of(),
                List.of());
    }

    public static VanillaSectionFeatureDependencyException forDependencies(
            String reason,
            List<ChunkPos> missingColumns,
            List<SectionPos> missingSections) {
        return new VanillaSectionFeatureDependencyException(
                reason,
                List.of(),
                missingSections,
                missingColumns);
    }

    public String reason() {
        return this.reason;
    }

    public List<BlockPos> missingBlocks() {
        return this.missingBlocks;
    }

    public List<SectionPos> missingSections() {
        return this.missingSections;
    }

    public List<ChunkPos> missingColumns() {
        return this.missingColumns;
    }

    public int missingDependencyCount() {
        return this.missingBlocks.size() + this.missingSections.size() + this.missingColumns.size();
    }

    @Nullable
    public BlockPos firstMissingBlock() {
        return this.missingBlocks.isEmpty() ? null : this.missingBlocks.get(0);
    }

    @Nullable
    public SectionPos firstMissingSection() {
        return this.missingSections.isEmpty() ? null : this.missingSections.get(0);
    }

    @Nullable
    public ChunkPos firstMissingColumn() {
        return this.missingColumns.isEmpty() ? null : this.missingColumns.get(0);
    }

    private static String buildMessage(
            String reason,
            List<BlockPos> missingBlocks,
            List<SectionPos> missingSections,
            List<ChunkPos> missingColumns) {
        int count = missingBlocks.size() + missingSections.size() + missingColumns.size();
        StringBuilder message = new StringBuilder("Cannot run FEATURES: ")
                .append(reason)
                .append(" (missing ")
                .append(count)
                .append(" final-state dependenc")
                .append(count == 1 ? "y" : "ies")
                .append(')');
        if (!missingBlocks.isEmpty()) {
            message.append(" at block ").append(missingBlocks.get(0));
        } else if (!missingSections.isEmpty()) {
            message.append(" at section ").append(missingSections.get(0));
        } else if (!missingColumns.isEmpty()) {
            message.append(" at column ").append(missingColumns.get(0));
        }
        return message.toString();
    }
}
