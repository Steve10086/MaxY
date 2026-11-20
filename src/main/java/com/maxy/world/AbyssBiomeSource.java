package com.maxy.world;

import java.util.List;
import java.util.stream.Stream;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/**
 * World 2's biomes: {@code surface} everywhere but in the abysses' biome regions (the whole pit
 * and {@link Abyss#BIOME_MARGIN} around it), where each terrace has its own biome ({@code abyss},
 * one per tier from the top down).
 */
public final class AbyssBiomeSource extends BiomeSource {
    public static final MapCodec<AbyssBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BiomeSource.CODEC.fieldOf("surface").forGetter(source -> source.surface),
            Biome.CODEC.listOf().fieldOf("abyss").forGetter(source -> source.abyss))
            .apply(instance, AbyssBiomeSource::new));

    private final BiomeSource surface;
    private final List<Holder<Biome>> abyss;

    public AbyssBiomeSource(BiomeSource surface, List<Holder<Biome>> abyss) {
        this.surface = surface;
        this.abyss = List.copyOf(abyss);
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.concat(this.surface.possibleBiomes().stream(), this.abyss.stream()).distinct();
    }

    /** Whether {@code biome} is one of the abysses' own. */
    public boolean isAbyss(Holder<Biome> biome) {
        return this.abyss.contains(biome);
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
        int blockY = QuartPos.toBlock(y);
        if (!this.abyss.isEmpty()
                && Abyss.inBiomeRegion(blockY, AbyssDensity.distance(QuartPos.toBlock(x) + 2, QuartPos.toBlock(z) + 2))) {
            return this.abyss.get(Math.min(Abyss.biomeTier(blockY), this.abyss.size() - 1));
        }
        return this.surface.getNoiseBiome(x, y, z, sampler);
    }
}
