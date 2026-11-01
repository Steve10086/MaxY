package com.maxy.section;

import java.util.Arrays;

/**
 * Ticket levels for sections, mirroring the numeric contract of {@code net.minecraft.server.level.ChunkLevel}.
 *
 * <p>This class intentionally does not depend on {@code ChunkPyramid}: the section pyramid is a
 * later milestone. The accumulated dependency sequence below is the fixed contract for P1 and is
 * locked by unit tests.</p>
 */
public final class SectionLevel {
    public static final int FULL_SECTION_LEVEL = 33;
    public static final int BLOCK_TICKING_LEVEL = 32;
    public static final int ENTITY_TICKING_LEVEL = 31;
    public static final int RADIUS_AROUND_FULL_SECTION = 11;
    public static final int MAX_LEVEL = FULL_SECTION_LEVEL + RADIUS_AROUND_FULL_SECTION;

    /**
     * Accumulated dependencies of a fully generated section, indexed by dependency distance,
     * mirroring {@code ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FULL)}.
     * The target status itself is handled separately by {@link #getStatusAroundFullSection}.
     */
    private static final SectionStatus[] FULL_SECTION_DEPENDENCIES = {
            SectionStatus.SPAWN,
            SectionStatus.INITIALIZE_LIGHT,
            SectionStatus.CARVERS,
            SectionStatus.BIOMES,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_STARTS
    };

    private static final int[] LEVEL_BY_STATUS = createLevelByStatus();

    private SectionLevel() {
    }

    /**
     * Derives the ticket level for every status using the same "radius of dependency" rule as
     * {@code ChunkDependencies}: a status can be satisfied by any dependency at or after it.
     */
    private static int[] createLevelByStatus() {
        int[] levels = new int[SectionStatus.getStatusList().size()];
        Arrays.fill(levels, MAX_LEVEL);

        for (int radius = 0; radius < FULL_SECTION_DEPENDENCIES.length; radius++) {
            int maxIndex = FULL_SECTION_DEPENDENCIES[radius].getIndex();
            for (int index = 0; index <= maxIndex; index++) {
                levels[index] = FULL_SECTION_LEVEL + radius;
            }
        }

        levels[SectionStatus.FULL.getIndex()] = FULL_SECTION_LEVEL;
        return levels;
    }

    /**
     * Status that must be generated at a given ticket level.
     *
     * <p>{@code level <= 33} yields {@link SectionStatus#FULL}. Levels above
     * {@link #MAX_LEVEL} yield {@link SectionStatus#EMPTY}.</p>
     */
    public static SectionStatus generationStatus(int level) {
        return getStatusAroundFullSection(level - FULL_SECTION_LEVEL, SectionStatus.EMPTY);
    }

    /**
     * Status at {@code distance} sections from a fully generated section.
     *
     * <p>Distance 0 (or negative) is {@link SectionStatus#FULL}; distances 1..11 follow the
     * accumulated dependency sequence; anything farther returns {@code fallback}.</p>
     */
    public static SectionStatus getStatusAroundFullSection(int distance, SectionStatus fallback) {
        if (distance > RADIUS_AROUND_FULL_SECTION) {
            return fallback;
        }
        if (distance <= 0) {
            return SectionStatus.FULL;
        }

        return FULL_SECTION_DEPENDENCIES[distance];
    }

    public static int byStatus(SectionStatus status) {
        return LEVEL_BY_STATUS[status.getIndex()];
    }

    public static FullSectionStatus fullStatus(int level) {
        if (level <= ENTITY_TICKING_LEVEL) {
            return FullSectionStatus.ENTITY_TICKING;
        }
        if (level <= BLOCK_TICKING_LEVEL) {
            return FullSectionStatus.BLOCK_TICKING;
        }
        if (level <= FULL_SECTION_LEVEL) {
            return FullSectionStatus.FULL;
        }

        return FullSectionStatus.INACCESSIBLE;
    }

    public static int byStatus(FullSectionStatus status) {
        return switch (status) {
            case INACCESSIBLE -> MAX_LEVEL;
            case FULL -> FULL_SECTION_LEVEL;
            case BLOCK_TICKING -> BLOCK_TICKING_LEVEL;
            case ENTITY_TICKING -> ENTITY_TICKING_LEVEL;
        };
    }

    public static boolean isEntityTicking(int level) {
        return level <= ENTITY_TICKING_LEVEL;
    }

    public static boolean isBlockTicking(int level) {
        return level <= BLOCK_TICKING_LEVEL;
    }

    public static boolean isLoaded(int level) {
        return level <= MAX_LEVEL;
    }
}
