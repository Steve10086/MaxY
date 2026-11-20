package com.maxy.world;

import javax.annotation.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * While a structure of one tier generates, it sees that tier as its native dimension: heights in
 * the tier's native coordinates ({@code world y = native y + shift}), a height accessor bounded to
 * the tier, and base heights / base columns from the tier's blocks only. The finished pieces are
 * moved by {@code shift} into the tier (StructureTierMixin, NoiseColumnWindowMixin).
 */
public final class TierContext {
    /** A tier as a native dimension: native range [nativeMin, nativeMin + height) maps to world + shift. */
    public record Native(MaxYWorldTypes.Tier tier, int shift, int nativeMin, int height) {
        public int worldMin() {
            return this.nativeMin + this.shift;
        }

        public LevelHeightAccessor nativeAccessor() {
            return LevelHeightAccessor.create(this.nativeMin, this.height);
        }
    }

    private static final ThreadLocal<Native> CURRENT = new ThreadLocal<>();

    private TierContext() {
    }

    @Nullable
    public static Native current() {
        return CURRENT.get();
    }

    public static void set(@Nullable Native context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
    }

    /** The native tier a structure generates in, or null outside tiered world types or for mixed-tier structures. */
    @Nullable
    public static Native forStructure(ChunkGenerator generator, BiomeSource biomeSource, Structure structure) {
        if (!(generator instanceof NoiseBasedChunkGenerator noise) || !(biomeSource instanceof TieredBiomeSource tiered)) {
            return null;
        }
        MaxYWorldTypes.Tiers tiers = MaxYWorldTypes.tiers(noise.generatorSettings().value());
        if (tiers == null) {
            return null;
        }
        MaxYWorldTypes.Tier tier = null;
        for (Holder<Biome> biome : structure.biomes()) {
            MaxYWorldTypes.Tier biomeTier = tiered.tierOf(biome);
            if (biomeTier == null) {
                continue;
            }
            if (tier != null && tier != biomeTier) {
                return null;
            }
            tier = biomeTier;
        }
        return tier == null ? null : forTier(tiers, tier);
    }

    public static Native forTier(MaxYWorldTypes.Tiers tiers, MaxYWorldTypes.Tier tier) {
        return switch (tier) {
            // Vanilla's Nether: lava sea at 32; the tier's at netherLavaLevel.
            case NETHER -> {
                int shift = tiers.netherLavaLevel() - 32;
                yield new Native(tier, shift, tiers.netherBottom() - shift, tiers.netherTop() - tiers.netherBottom());
            }
            // Vanilla's End: y 0..256. Below it (world [endBottom, endShift)) is the void over the overworld.
            case END -> new Native(tier, tiers.endShift(), 0, tiers.endTop() - tiers.endShift());
            case OVERWORLD -> new Native(tier, 0, tiers.netherTop(), tiers.endBottom() - tiers.netherTop());
        };
    }
}
