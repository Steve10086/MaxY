package com.maxy.section.generation;

import javax.annotation.Nullable;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Per-thread state of one section's decoration pass, read by {@code PlacedFeatureMixin} and
 * {@code StructureStartMixin}. Outside a pass (vanilla whole-chunk generation) it is absent and
 * the hooks do nothing.
 *
 * <p>Features: every section evaluates the column's placement modifiers exactly like vanilla,
 * then places only the top-level positions whose Y is inside its own 16 blocks. Each top-level
 * position gets its own random, derived from (decoration seed, step, feature index, position
 * index), so a placement's outcome never shifts the positions or outcomes of the others. That is
 * what makes a section's result independent of which other sections exist or ran first. Nested
 * placements (a feature placing another placed feature) run unchanged inside their parent.</p>
 *
 * <p>Structures: pieces are clipped to the section's box by vanilla
 * {@code StructureStart.placeInChunk}; {@code Structure.afterPlace}, which vanilla calls once per
 * chunk, runs only for the section that owns the structure (see {@link #beginStructure}).</p>
 */
public final class SectionDecorationContext {
    private static final ThreadLocal<SectionDecorationContext> CURRENT = new ThreadLocal<>();

    private final int bandMinY;
    private final int bandMaxY;
    private final long decorationSeed;
    private final BoundingBox columnBox;
    private long featureSeed;
    private int positionIndex;
    private int depth;
    private boolean structureOwner;

    private SectionDecorationContext(int bandMinY, long decorationSeed, BoundingBox columnBox) {
        this.bandMinY = bandMinY;
        this.bandMaxY = bandMinY + 16;
        this.decorationSeed = decorationSeed;
        this.columnBox = columnBox;
    }

    public static SectionDecorationContext begin(int bandMinY, long decorationSeed, BoundingBox columnBox) {
        SectionDecorationContext context = new SectionDecorationContext(bandMinY, decorationSeed, columnBox);
        CURRENT.set(context);
        return context;
    }

    public static void end() {
        CURRENT.remove();
    }

    @Nullable
    public static SectionDecorationContext current() {
        return CURRENT.get();
    }

    /** Called before each vanilla {@code placeWithBiomeCheck} of the column's feature list. */
    public void beginFeature(int step, int featureIndex) {
        this.featureSeed = RandomSupport.mixStafford13(
                RandomSupport.mixStafford13(this.decorationSeed + step) + featureIndex);
        this.positionIndex = 0;
    }

    /** True while the hook is inside a top-level placement it already handled. */
    public boolean nested() {
        return this.depth > 0;
    }

    /** Index of the next top-level position; consumed for every position, placed or not. */
    public int nextPosition() {
        return this.positionIndex++;
    }

    public int bandMinY() {
        return this.bandMinY;
    }

    public boolean inBand(int y) {
        return y >= this.bandMinY && y < this.bandMaxY;
    }

    public RandomSource positionRandom(int positionIndex) {
        return new WorldgenRandom(new XoroshiroRandomSource(
                RandomSupport.mixStafford13(this.featureSeed + positionIndex)));
    }

    public void enterPlacement() {
        this.depth++;
    }

    public void exitPlacement() {
        this.depth--;
    }

    /**
     * Marks whether this section owns the structure whose {@code placeInChunk} is about to run:
     * the section containing the bottom of the structure's bounding box, clamped to the level.
     */
    public void beginStructure(boolean owner) {
        this.structureOwner = owner;
    }

    public boolean structureOwner() {
        return this.structureOwner;
    }

    /** The whole column's box, handed to {@code afterPlace} like vanilla's chunk box. */
    public BoundingBox columnBox() {
        return this.columnBox;
    }
}
