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
        this.nearX = target.getPos().x * 4 - 1;
        this.nearY = target.targetSectionY() * 4 - 1;
        this.nearZ = target.getPos().z * 4 - 1;
        this.generator = Objects.requireNonNull(generator, "generator");
        this.randomState = Objects.requireNonNull(randomState, "randomState");
        this.neighbour = neighbour;
    }

    private static ChunkStep stepTo(ChunkStatus status) {
        return ChunkPyramid.GENERATION_PYRAMID.getStepTo(Objects.requireNonNull(status, "status"));
    }

    @Override
    public ChunkAccess getChunk(int chunkX, int chunkZ) {
        if (this.neighbour instanceof CarverBiomeChunk carverBiomes) {
            carverBiomes.select(chunkX, chunkZ);
        }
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

    // The quarts of the target section and one quart around it (biome zoom reads the corners of
    // each block's cell, half of them outside the section): per pass, filled on first use.
    private static final int NEAR = 6;
    @SuppressWarnings("unchecked")
    private final Holder<Biome>[] near = new Holder[NEAR * NEAR * NEAR];
    private final int nearX;
    private final int nearY;
    private final int nearZ;

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        int dx = quartX - this.nearX;
        int dy = quartY - this.nearY;
        int dz = quartZ - this.nearZ;
        if ((dx | dy | dz) >= 0 && dx < NEAR && dy < NEAR && dz < NEAR) {
            int index = (dy * NEAR + dz) * NEAR + dx;
            Holder<Biome> biome = this.near[index];
            if (biome == null) {
                biome = this.lookupBiome(quartX, quartY, quartZ);
                this.near[index] = biome;
            }
            return biome;
        }
        return this.lookupBiome(quartX, quartY, quartZ);
    }

    private Holder<Biome> lookupBiome(int quartX, int quartY, int quartZ) {
        // The target section's biomes were filled from the same source at NOISE.
        Holder<Biome> own = this.target.targetBiome(quartX, quartY, quartZ);
        if (own != null) {
            return own;
        }
        long key = BlockPos.asLong(quartX, quartY, quartZ);
        Holder<Biome> cached = this.biomeCache.get(key);
        if (cached != null) {
            return cached;
        }

        Holder<Biome> biome = sharedBiome(this.generator, this.randomState, quartX, quartY, quartZ, key);
        this.biomeCache.put(key, biome);
        return biome;
    }

    // ponytail: one bounded LRU per random state shared by all section regions (and worker
    // threads). Vanilla samples each chunk's biomes once at BIOMES; per-section regions used to
    // re-sample every quart from the biome source for each section.
    private static final int SHARED_BIOME_CAPACITY = 1 << 18;
    private static final java.util.Map<RandomState, java.util.Map<Long, Holder<Biome>>> SHARED_BIOMES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private record SharedBiomes(RandomState randomState, java.util.Map<Long, Holder<Biome>> biomes) {
    }

    private static volatile SharedBiomes lastShared;

    /** Shared, lock-free quart biome lookup (see SHARED_BIOMES). */
    static Holder<Biome> sharedBiome(ChunkGenerator generator, RandomState randomState, int quartX, int quartY, int quartZ) {
        return sharedBiome(generator, randomState, quartX, quartY, quartZ, BlockPos.asLong(quartX, quartY, quartZ));
    }

    private static Holder<Biome> sharedBiome(
            ChunkGenerator generator, RandomState randomState, int quartX, int quartY, int quartZ, long key) {
        // The synchronized map only when the random state changes: it took a global lock per lookup.
        SharedBiomes last = lastShared;
        java.util.Map<Long, Holder<Biome>> cache;
        if (last != null && last.randomState() == randomState) {
            cache = last.biomes();
        } else {
            cache = SHARED_BIOMES.computeIfAbsent(randomState, state -> new java.util.concurrent.ConcurrentHashMap<>());
            lastShared = new SharedBiomes(randomState, cache);
        }
        Holder<Biome> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Holder<Biome> biome = generator.getBiomeSource().getNoiseBiome(quartX, quartY, quartZ, randomState.sampler());
        if (cache.size() > SHARED_BIOME_CAPACITY) {
            // ponytail: wholesale clear instead of LRU, so lookups stay lock-free for the workers.
            cache.clear();
        }
        cache.put(key, biome);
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

    /**
     * The region is the {@code WorldGenerationContext} source for {@code buildSurface}
     * ({@code bedrock_floor = bottom()..aboveBottom(5)} and every other {@code aboveBottom}
     * anchor). It reports the level height, never the section or the temporary surface scan
     * window of the target facade; otherwise a fresh section-bounded column puts bedrock at the
     * bottom of every surface section.
     */
    @Override
    public int getMinBuildHeight() {
        return this.target.levelMinY();
    }

    @Override
    public int getHeight() {
        return this.target.levelHeight();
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
