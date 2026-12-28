package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionTable;
import com.maxy.section.TakenSections;
import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;

import java.util.function.BiConsumer;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Distant Horizons finds a chunk's lowest and highest non-empty section by walking {@code getSections()}, which a
 * sparse chunk does not have (and which the column guard rejects). For a sparse chunk the two values are filled into
 * DH's own cache from the held sections before it looks, so it never asks for the array. Skipped when Distant Horizons
 * is not installed.
 *
 * <p>DH converts a chunk some time after taking it, and by then an unloaded sparse chunk has dropped its sections:
 * its block and light source reads fall back to the sections held when the wrapper was made.</p>
 *
 * <p>Our build of DH also asks which sections the chunk holds, and keeps its stored blocks for the others.</p>
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper", remap = false)
public abstract class DistantHorizonsChunkMixin {
    @Shadow
    @Final
    private ChunkAccess chunk;

    @Shadow
    @Final
    private ILevelWrapper wrappedLevel;

    @Shadow
    private int minNonEmptyHeight;

    @Shadow
    private int maxNonEmptyHeight;

    /** Null for a dense chunk. */
    @Unique
    private TakenSections maxy$taken;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void maxy$take(CallbackInfo callbackInfo) {
        SectionTable table = ColumnSections.table(this.chunk);
        if (table != null) {
            this.maxy$taken = new TakenSections(table);
        }
    }

    @WrapOperation(method = "getBlockState*", require = 2, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState maxy$blockState(ChunkAccess accessed, BlockPos pos, Operation<BlockState> original) {
        LevelChunkSection section = this.maxy$taken == null ? null : this.maxy$taken.get(pos.getY() >> 4);
        return section == null ? original.call(accessed, pos)
                : section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    /**
     * Reads biomes directly from the snapshotted held sections so off-thread {@code LodDataBuilder.createFromChunk}
     * never triggers full 3D climate-noise recomputation on unloaded air sections inside a 512-block vertical page.
     * Unloaded sections fall back to the vertically nearest held section (and our DH build discards unloaded sections
     * via {@link #getKnownSectionYs} anyway).
     */
    @Inject(method = "getBiome", at = @At("HEAD"), cancellable = true)
    private void maxy$biome(int relX, int blockY, int relZ, CallbackInfoReturnable<IBiomeWrapper> cir) {
        if (this.maxy$taken == null) {
            return;
        }
        int sectionY = blockY >> 4;
        LevelChunkSection section = this.maxy$taken.get(sectionY);
        int qx = (relX >> 2) & 3;
        int qz = (relZ >> 2) & 3;
        if (section != null) {
            cir.setReturnValue(BiomeWrapper.getBiomeWrapper(
                    section.getNoiseBiome(qx, (blockY >> 2) & 3, qz), this.wrappedLevel));
            return;
        }
        SectionTable all = this.maxy$taken.all();
        LevelChunkSection nearest = all.nearest(sectionY);
        if (nearest != null) {
            int[] ys = all.rawYs();
            int qy = sectionY < ys[0] ? 0 : (sectionY > ys[ys.length - 1] ? 3 : ((blockY >> 2) & 3));
            cir.setReturnValue(BiomeWrapper.getBiomeWrapper(
                    nearest.getNoiseBiome(qx, qy, qz), this.wrappedLevel));
        }
    }

    @WrapOperation(method = "getWorldBlockLightPosList", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;findBlockLightSources(Ljava/util/function/BiConsumer;)V"))
    private void maxy$lightSources(ChunkAccess accessed, BiConsumer<BlockPos, BlockState> consumer,
            Operation<Void> original) {
        original.call(accessed, consumer);
        if (this.maxy$taken != null) {
            this.maxy$taken.forEachDropped(
                    (sectionY, section) -> ColumnSections.lightSources(accessed, sectionY, section, consumer));
        }
    }

    /**
     * DH's "not computed yet" is MIN_VALUE for the low end and MAX_VALUE for the high end. The low end is the lowest
     * held section even when it is air: DH reads the chunk from there up, and every section it is told the chunk holds
     * ({@link #getKnownSectionYs}) replaces the stored LOD, so a held air section below it would be left with no data.
     */
    @Inject(method = "getMinNonEmptyHeight", at = @At("HEAD"))
    private void maxy$min(CallbackInfoReturnable<Integer> cir) {
        if (this.minNonEmptyHeight == Integer.MIN_VALUE && this.maxy$taken != null) {
            SectionTable all = this.maxy$taken.all();
            int[] ys = all.rawYs();
            int[] range = ColumnSections.nonAirRange(this.chunk, all);
            this.minNonEmptyHeight = ys.length == 0 ? range[0] : Math.min(range[0], ys[0] * 16);
            if (this.maxNonEmptyHeight == Integer.MAX_VALUE) {
                this.maxNonEmptyHeight = range[1];
            }
        }
    }

    @Inject(method = "getMaxNonEmptyHeight", at = @At("HEAD"))
    private void maxy$max(CallbackInfoReturnable<Integer> cir) {
        if (this.maxNonEmptyHeight == Integer.MAX_VALUE && this.maxy$taken != null) {
            SectionTable all = this.maxy$taken.all();
            int[] range = ColumnSections.nonAirRange(this.chunk, all);
            this.maxNonEmptyHeight = range[1];
            if (this.minNonEmptyHeight == Integer.MIN_VALUE) {
                int[] ys = all.rawYs();
                this.minNonEmptyHeight = ys.length == 0 ? range[0] : Math.min(range[0], ys[0] * 16);
            }
        }
    }

    /** Implements {@code IChunkWrapper#getKnownSectionYs} of our DH build; the official build never calls it. */
    public int[] getKnownSectionYs() {
        return this.maxy$taken == null ? null : this.maxy$taken.all().ys();
    }
}
