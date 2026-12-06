package com.maxy.mixin;

import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.maxy.section.ColumnSections;
import com.maxy.section.HeightmapScan;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.ColumnMetadataUnavailableException;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Heightmaps of sparse chunks without the walk down the level's height. Vanilla, when the block that was a column's top is
 * removed, reads block by block down to the level's minimum (a level with a million blocks of height: a quarter of a
 * second per removal per heightmap, and the sections that are not held read as air, so the column's height fell to the
 * level's bottom whatever ground lay below). Priming a heightmap walks the same way. Both look through the held sections
 * only; below the lowest one the removal falls back to the surface the column was generated with (its metadata).
 */
@Mixin(Heightmap.class)
public abstract class HeightmapSparseMixin {
    @Shadow
    @Final
    private ChunkAccess chunk;

    @Shadow
    @Final
    private Predicate<BlockState> isOpaque;

    @Shadow
    public abstract int getFirstAvailable(int x, int z);

    @Inject(method = "update", at = @At("HEAD"), cancellable = true)
    private void maxy$sparseUpdate(int x, int y, int z, BlockState state, CallbackInfoReturnable<Boolean> cir) {
        if (!ColumnSections.isSparse(this.chunk)) {
            return;
        }
        int first = this.getFirstAvailable(x, z);
        // Vanilla's own cases: far below the surface, or a block that raises it.
        if (y <= first - 2 || this.isOpaque.test(state) || first - 1 != y) {
            return;
        }
        int height = HeightmapScan.highestAtOrBelow(this.chunk, this.isOpaque, x, z, y - 1);
        if (height == HeightmapScan.NONE) {
            height = this.maxy$belowHeld(x, z, y);
        }
        ((HeightmapAccessor) (Object) this).maxy$setHeight(x, z, height);
        cir.setReturnValue(true);
    }

    /**
     * The column's height when no held section below the removed block has one: the lower of the surface it was generated
     * with and the bottom of the lowest held section (the ground below the held sections is not loaded, not air).
     */
    private int maxy$belowHeld(int x, int z, int removedY) {
        int minY = this.chunk.getMinBuildHeight();
        int height = Math.min(HeightmapScan.lowestHeldBase(this.chunk, removedY), removedY);
        if (ColumnSections.owner(this.chunk) instanceof LevelChunk levelChunk && levelChunk.getLevel() instanceof ServerLevel level) {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                for (Map.Entry<Heightmap.Types, Heightmap> entry : this.chunk.getHeightmaps()) {
                    if (entry.getValue() == (Object) this) {
                        try {
                            height = Math.min(height, runtime.getColumnMetadata(levelChunk.getPos().toLong()).height(entry.getKey(), x, z));
                        } catch (ColumnMetadataUnavailableException ignored) {
                            // No metadata: the bottom of the held sections.
                        }
                    }
                }
            }
        }
        return Math.max(minY, height);
    }

    /** Priming over the held sections; what is not held is air, as it reads in vanilla's walk. */
    @Inject(method = "primeHeightmaps", at = @At("HEAD"), cancellable = true)
    private static void maxy$sparsePrime(ChunkAccess chunk, Set<Heightmap.Types> types, CallbackInfo callbackInfo) {
        if (!ColumnSections.isSparse(chunk)) {
            return;
        }
        int minY = chunk.getMinBuildHeight();
        int top = HeightmapScan.highestHeldTop(chunk, minY - 1);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (Heightmap.Types type : types) {
                    int height = HeightmapScan.highestAtOrBelow(chunk, type.isOpaque(), x, z, top);
                    ((HeightmapAccessor) chunk.getOrCreateHeightmapUnprimed(type)).maxy$setHeight(x, z,
                            height == HeightmapScan.NONE ? minY : height);
                }
            }
        }
        callbackInfo.cancel();
    }
}
