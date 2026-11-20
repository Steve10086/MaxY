package com.maxy.world;

import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Dimension rules per tier: at a position in a tiered world type's Nether or End tier, vanilla's
 * rule checks (water evaporating, beds, respawn anchors, piglin conversion, raids, compass and
 * clock, lava speed) see vanilla's Nether or End dimension type. Both sides: the tiers come from
 * the level's dimension type id, which the client knows too.
 */
public final class TierRules {
    private static final ThreadLocal<BlockPos> FLUID_POS = new ThreadLocal<>();
    /** Client: the entity holding the compass being rendered (TierRulesClientMixin). */
    public static final ThreadLocal<net.minecraft.world.entity.Entity> COMPASS_HOLDER = new ThreadLocal<>();

    private TierRules() {
    }

    /** World 2's abyss biomes: Nether rules and lighting inside the abysses. */
    public static final net.minecraft.tags.TagKey<net.minecraft.world.level.biome.Biome> ABYSS = net.minecraft.tags.TagKey.create(
            Registries.BIOME, ResourceLocation.fromNamespaceAndPath(com.maxy.MaxYMod.MODID, "abyss"));

    /**
     * The dimension type whose rules apply at {@code pos}: by tier in World 1, the Nether's in
     * World 2's abyss biomes, the level's own elsewhere.
     */
    public static DimensionType at(LevelReader level, BlockPos pos) {
        if (MaxYWorldTypes.isAbyssWorld(level)) {
            return level.getBiome(pos).is(ABYSS)
                    ? level.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.NETHER)
                    : level.dimensionType();
        }
        return at(level, pos.getY());
    }

    public static DimensionType at(LevelReader level, int y) {
        MaxYWorldTypes.Tiers tiers = tiers(level);
        if (tiers == null) {
            return level.dimensionType();
        }
        var types = level.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
        return switch (tiers.tierAt(y)) {
            case NETHER -> types.getOrThrow(BuiltinDimensionTypes.NETHER);
            case END -> types.getOrThrow(BuiltinDimensionTypes.END);
            case OVERWORLD -> level.dimensionType();
        };
    }

    /** {@link #at} for the position of the fluid tick running on this thread, or the level's own type. */
    public static DimensionType atFluid(LevelReader level) {
        BlockPos pos = FLUID_POS.get();
        return pos == null ? level.dimensionType() : at(level, pos);
    }

    public static <T> T withFluidPos(BlockPos pos, Supplier<T> action) {
        BlockPos outer = FLUID_POS.get();
        FLUID_POS.set(pos);
        try {
            return action.get();
        } finally {
            if (outer == null) {
                FLUID_POS.remove();
            } else {
                FLUID_POS.set(outer);
            }
        }
    }

    @Nullable
    private static MaxYWorldTypes.Tiers tiers(LevelReader level) {
        return MaxYWorldTypes.tiersOf(level);
    }
}
