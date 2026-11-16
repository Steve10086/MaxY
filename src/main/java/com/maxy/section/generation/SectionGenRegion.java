package com.maxy.section.generation;

import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.server.level.WorldGenRegion;

/**
 * Section-bounded {@link WorldGenRegion} for vanilla generator stages that take a region.
 *
 * <p>The region is centered on one target column facade. By default every chunk lookup resolves
 * to that facade, and writes outside the target section are counted and discarded by
 * {@link VanillaSectionTargetChunkAccess}. CARVERS can supply a one-section neighbour facade for
 * the biome-settings lookup only; it is not a source of neighbour block data. It is intentionally
 * not a general worldgen region: stages that genuinely need neighbouring column state must go
 * through the P3 dependency/final-state path instead of silently reading a whole column through
 * this adapter.</p>
 */
public final class SectionGenRegion extends WorldGenRegion {
    private final VanillaSectionTargetChunkAccess target;
    private final ChunkGenerator generator;
    private final RandomState randomState;
    private final Long2ObjectOpenHashMap<Holder<Biome>> biomeCache = new Long2ObjectOpenHashMap<>();
    @Nullable
    private final ChunkAccess neighbour;

    public SectionGenRegion(
            ServerLevel level,
            ChunkGenerator generator,
            RandomState randomState,
            VanillaSectionTargetChunkAccess target) {
        this(level, generator, randomState, target, ChunkStatus.SURFACE, null);
    }

    public SectionGenRegion(
            ServerLevel level,
            ChunkGenerator generator,
            RandomState randomState,
            VanillaSectionTargetChunkAccess target,
            ChunkStatus status,
            @Nullable ChunkAccess neighbour) {
        super(
                Objects.requireNonNull(level, "level"),
                null,
                stepTo(status),
                Objects.requireNonNull(target, "target"));
        this.target = target;
        this.generator = Objects.requireNonNull(generator, "generator");
        this.randomState = Objects.requireNonNull(randomState, "randomState");
        this.neighbour = neighbour;
    }

    private static ChunkStep stepTo(ChunkStatus status) {
        return ChunkPyramid.GENERATION_PYRAMID.getStepTo(Objects.requireNonNull(status, "status"));
    }

    @Override
    public ChunkAccess getChunk(int chunkX, int chunkZ) {
        return this.neighbour == null ? this.target : this.neighbour;
    }

    @Override
    public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean requireChunk) {
        return this.neighbour == null ? this.target : this.neighbour;
    }

    @Override
    public boolean hasChunk(int chunkX, int chunkZ) {
        return true;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return this.target.getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.target.getFluidState(pos);
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        long key = BlockPos.asLong(quartX, quartY, quartZ);
        Holder<Biome> cached = this.biomeCache.get(key);
        if (cached != null) {
            return cached;
        }

        Holder<Biome> biome = this.generator.getBiomeSource()
                .getNoiseBiome(quartX, quartY, quartZ, this.randomState.sampler());
        this.biomeCache.put(key, biome);
        return biome;
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int quartX, int quartY, int quartZ) {
        return this.generator.getBiomeSource()
                .getNoiseBiome(quartX, quartY, quartZ, this.randomState.sampler());
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return this.target.getHeight(type, x & 15, z & 15);
    }

    @Override
    public int getMinBuildHeight() {
        return this.target.getMinBuildHeight();
    }

    @Override
    public int getHeight() {
        return this.target.getHeight();
    }

    @Override
    public ChunkPos getCenter() {
        return this.target.getPos();
    }

    @Override
    @Nullable
    public net.minecraft.world.entity.player.Player getNearestPlayer(
            double x,
            double y,
            double z,
            double distance,
            java.util.function.Predicate<net.minecraft.world.entity.Entity> predicate) {
        return null;
    }
}
