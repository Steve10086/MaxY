package com.maxy.world;

import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/**
 * Three biome sources stacked in Y: {@code nether} below {@code nether_top}, {@code end} from
 * {@code end_bottom} up, {@code overworld} between. All read the same climate sampler; the
 * generator's router supplies each tier's climate values at that tier's heights.
 */
public final class TieredBiomeSource extends BiomeSource {
    public static final MapCodec<TieredBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BiomeSource.CODEC.fieldOf("nether").forGetter(source -> source.nether),
            BiomeSource.CODEC.fieldOf("overworld").forGetter(source -> source.overworld),
            BiomeSource.CODEC.fieldOf("end").forGetter(source -> source.end),
            Codec.INT.fieldOf("nether_top").forGetter(source -> source.netherTop),
            Codec.INT.fieldOf("end_bottom").forGetter(source -> source.endBottom))
            .apply(instance, TieredBiomeSource::new));

    private final BiomeSource nether;
    private final BiomeSource overworld;
    private final BiomeSource end;
    private final int netherTop;
    private final int endBottom;

    public TieredBiomeSource(BiomeSource nether, BiomeSource overworld, BiomeSource end, int netherTop, int endBottom) {
        this.nether = nether;
        this.overworld = overworld;
        this.end = end;
        this.netherTop = netherTop;
        this.endBottom = endBottom;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.of(this.nether, this.overworld, this.end)
                .flatMap(source -> source.possibleBiomes().stream())
                .distinct();
    }

    private volatile java.util.Map<Holder<Biome>, MaxYWorldTypes.Tier> tiers;

    /** The tier whose source can produce {@code biome}, or null if several (or none) can. */
    @javax.annotation.Nullable
    public MaxYWorldTypes.Tier tierOf(Holder<Biome> biome) {
        java.util.Map<Holder<Biome>, MaxYWorldTypes.Tier> map = this.tiers;
        if (map == null) {
            java.util.Map<Holder<Biome>, MaxYWorldTypes.Tier> built = new java.util.HashMap<>();
            java.util.Set<Holder<Biome>> shared = new java.util.HashSet<>();
            add(built, shared, this.nether, MaxYWorldTypes.Tier.NETHER);
            add(built, shared, this.overworld, MaxYWorldTypes.Tier.OVERWORLD);
            add(built, shared, this.end, MaxYWorldTypes.Tier.END);
            shared.forEach(built::remove);
            this.tiers = map = built;
        }
        return map.get(biome);
    }

    private volatile java.util.Map<net.minecraft.world.level.levelgen.placement.PlacedFeature, MaxYWorldTypes.Tier> featureTiers;

    /** The tier whose biomes list {@code feature}, or null if several (or none) do. */
    @javax.annotation.Nullable
    public MaxYWorldTypes.Tier tierOf(net.minecraft.world.level.levelgen.placement.PlacedFeature feature) {
        java.util.Map<net.minecraft.world.level.levelgen.placement.PlacedFeature, MaxYWorldTypes.Tier> map = this.featureTiers;
        if (map == null) {
            java.util.Map<net.minecraft.world.level.levelgen.placement.PlacedFeature, MaxYWorldTypes.Tier> built = new java.util.IdentityHashMap<>();
            java.util.Set<net.minecraft.world.level.levelgen.placement.PlacedFeature> shared =
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Holder<Biome> biome : this.possibleBiomes()) {
                MaxYWorldTypes.Tier tier = this.tierOf(biome);
                for (net.minecraft.core.HolderSet<net.minecraft.world.level.levelgen.placement.PlacedFeature> step
                        : biome.value().getGenerationSettings().features()) {
                    for (Holder<net.minecraft.world.level.levelgen.placement.PlacedFeature> placed : step) {
                        if (tier == null) {
                            shared.add(placed.value());
                            continue;
                        }
                        MaxYWorldTypes.Tier previous = built.putIfAbsent(placed.value(), tier);
                        if (previous != null && previous != tier) {
                            shared.add(placed.value());
                        }
                    }
                }
            }
            shared.forEach(built::remove);
            this.featureTiers = map = built;
        }
        return map.get(feature);
    }

    private static void add(java.util.Map<Holder<Biome>, MaxYWorldTypes.Tier> map, java.util.Set<Holder<Biome>> shared,
            BiomeSource source, MaxYWorldTypes.Tier tier) {
        for (Holder<Biome> biome : source.possibleBiomes()) {
            if (map.putIfAbsent(biome, tier) != null) {
                shared.add(biome);
            }
        }
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
        int blockY = QuartPos.toBlock(y);
        BiomeSource source = blockY < this.netherTop ? this.nether : blockY >= this.endBottom ? this.end : this.overworld;
        return source.getNoiseBiome(x, y, z, sampler);
    }
}
