package com.maxy.api;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * A world's cave layers: the block-Y ranges whose unloaded sections default to no sky light (a cave
 * until sections above are loaded and say otherwise). Everything outside them defaults to full sky
 * light. A section belongs to a layer by its bottom block.
 *
 * <p>Each world sets its own, by dimension type ({@link #register}); a world without any uses
 * {@link #DEFAULT}, vanilla's overworld: dark below y 64.</p>
 */
public final class SkyLayers {
    /** Dark below y 64. */
    public static final SkyLayers DEFAULT = below(64);

    private static final Map<ResourceKey<DimensionType>, SkyLayers> BY_TYPE = new ConcurrentHashMap<>();

    /** Sorted, disjoint [from, to) pairs, flattened. */
    private final int[] ranges;

    private SkyLayers(int[] ranges) {
        this.ranges = ranges;
    }

    /** One cave layer from the bottom of the world up to (excluding) block {@code top}. */
    public static SkyLayers below(int top) {
        return new SkyLayers(new int[] {Integer.MIN_VALUE, top});
    }

    /** No cave layers: every unloaded section defaults to full sky light. */
    public static SkyLayers none() {
        return new SkyLayers(new int[0]);
    }

    /**
     * Cave layers {@code [from, to)} in blocks, pairs flattened ({@code from0, to0, from1, to1, ...}),
     * ascending and not overlapping; {@code Integer.MIN_VALUE} as a first {@code from} reaches the bottom.
     */
    public static SkyLayers of(int... ranges) {
        if (ranges.length % 2 != 0) {
            throw new IllegalArgumentException("ranges are from/to pairs");
        }
        for (int i = 0; i < ranges.length; i++) {
            boolean ordered = i == 0 || (i % 2 == 0 ? ranges[i] >= ranges[i - 1] : ranges[i] > ranges[i - 1]);
            if (!ordered) {
                throw new IllegalArgumentException("ranges must be non-empty, ascending and not overlapping");
            }
        }
        return new SkyLayers(ranges.clone());
    }

    /** Sets the cave layers of a dimension type; register during mod construction or common setup. Null removes them. */
    @Nullable
    public static SkyLayers register(ResourceKey<DimensionType> type, @Nullable SkyLayers layers) {
        Objects.requireNonNull(type, "type");
        return layers == null ? BY_TYPE.remove(type) : BY_TYPE.put(type, layers);
    }

    /** The layers of {@code level}'s dimension type, {@link #DEFAULT} when none were registered. */
    public static SkyLayers forLevel(@Nullable Level level) {
        if (level == null || BY_TYPE.isEmpty()) {
            return DEFAULT;
        }
        return level.dimensionTypeRegistration().unwrapKey().map(BY_TYPE::get).orElse(DEFAULT);
    }

    /** Whether the sky light of an unloaded section {@code sectionY} defaults to 0. */
    public boolean dark(int sectionY) {
        int bottom = (sectionY << 4);
        for (int i = 0; i < this.ranges.length; i += 2) {
            if (bottom < this.ranges[i]) {
                return false;
            }
            if (bottom < this.ranges[i + 1]) {
                return true;
            }
        }
        return false;
    }

    /** The default sky light of an unloaded section: 0 in a cave layer, else full. */
    public int defaultLight(int sectionY) {
        return this.dark(sectionY) ? 0 : 15;
    }

    /** Number of layers. */
    public int count() {
        return this.ranges.length / 2;
    }

    /**
     * Top section (inclusive) of layer {@code index} counted from the highest, clamped below
     * {@code maxSection}; {@link Integer#MIN_VALUE} when the layer lies wholly under {@code minSection}. A
     * layer above the level has a top under its {@link #bottomSection}: no sections.
     */
    public int topSection(int index, int minSection, int maxSection) {
        int top = Math.min(((this.ranges[this.ranges.length - 2 * index - 1] - 1) >> 4), maxSection - 1);
        return top < minSection ? Integer.MIN_VALUE : top;
    }

    /** Lowest section of layer {@code index} counted from the highest, clamped like {@link #topSection}. */
    public int bottomSection(int index, int minSection, int maxSection) {
        int from = this.ranges[this.ranges.length - 2 * index - 2];
        return from == Integer.MIN_VALUE ? minSection : Math.max(minSection, ((from - 1) >> 4) + 1);
    }

    @Override
    public String toString() {
        return "SkyLayers" + Arrays.toString(this.ranges);
    }
}
