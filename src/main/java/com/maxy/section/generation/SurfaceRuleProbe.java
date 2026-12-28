package com.maxy.section.generation;

import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import com.maxy.mixin.SurfaceRulesContextAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;

/**
 * Evaluates a generator's {@link SurfaceRules.RuleSource} directly at a handful of probe points to find a biome's
 * representative surface block in O(1), without constructing or generating any chunks.
 *
 * <p>Extends {@link SurfaceRules} solely to access the {@code protected} {@link SurfaceRules.Context} and
 * {@link SurfaceRules.SurfaceRule} types without an AccessTransformer.</p>
 */
final class SurfaceRuleProbe extends SurfaceRules {
    private static final int[][] PROBE_OFFSETS = {
            {0, 0}, {4, 0}, {-4, 0}, {0, 4}, {0, -4}
    };

    private static final Constructor<Context> CONTEXT_CTOR = resolveContextConstructor();

    private SurfaceRuleProbe() {
    }

    private static Constructor<Context> resolveContextConstructor() {
        try {
            Constructor<Context> ctor = Context.class.getDeclaredConstructor(
                    SurfaceSystem.class,
                    RandomState.class,
                    ChunkAccess.class,
                    NoiseChunk.class,
                    Function.class,
                    Registry.class,
                    WorldGenerationContext.class);
            ctor.setAccessible(true);
            return ctor;
        } catch (ReflectiveOperationException exception) {
            return null;
        }
    }

    static BlockState resolveSurfaceBlock(
            ServerLevel level,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            NoiseGeneratorSettings settings,
            BlockState fallback,
            Holder<Biome> biome,
            int x,
            int surfaceY,
            int z) {
        if (CONTEXT_CTOR == null) {
            return fallback;
        }
        try {
            Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
            ProtoChunk probeChunk = new ProtoChunk(
                    new ChunkPos(x >> 4, z >> 4), UpgradeData.EMPTY, level, biomeRegistry, null);
            WorldGenerationContext worldGenCtx = new WorldGenerationContext(generator, level);
            Function<BlockPos, Holder<Biome>> biomeGetter = ignored -> biome;
            Context ctx = CONTEXT_CTOR.newInstance(
                    randomState.surfaceSystem(),
                    randomState,
                    probeChunk,
                    null,
                    biomeGetter,
                    biomeRegistry,
                    worldGenCtx);
            SurfaceRulesContextAccessor accessor = (SurfaceRulesContextAccessor) (Object) ctx;
            SurfaceRule rule = settings.surfaceRule().apply(ctx);

            int seaLevel = settings.seaLevel();
            int waterHeight = surfaceY < seaLevel ? seaLevel : Integer.MIN_VALUE;
            int minSurface = surfaceY - 16;

            Map<BlockState, Integer> counts = new HashMap<>(4);
            BlockState best = null;
            int bestCount = 0;
            for (int[] offset : PROBE_OFFSETS) {
                int px = x + offset[0];
                int pz = z + offset[1];
                accessor.maxy$updateXZ(px, pz);
                accessor.maxy$setLastMinSurfaceLevelUpdate(accessor.maxy$getLastUpdateXZ());
                accessor.maxy$setMinSurfaceLevel(minSurface);
                accessor.maxy$updateY(1, 6, waterHeight, px, surfaceY, pz);
                BlockState state = rule.tryApply(px, surfaceY, pz);
                if (state != null && !state.isAir()) {
                    int count = counts.merge(state, 1, Integer::sum);
                    if (count > bestCount) {
                        bestCount = count;
                        best = state;
                    }
                }
            }
            return best != null ? best : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
