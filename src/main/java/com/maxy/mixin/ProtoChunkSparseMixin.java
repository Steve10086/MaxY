package com.maxy.mixin;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import com.maxy.section.ColumnSections;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The parts of a ProtoChunk that vanilla keeps in per-height arrays, for a sparse chunk (ColumnSections): reads of a
 * section the chunk holds none of answer air without allocating it, a write of air there allocates nothing, and the
 * post-processing marks go to the chunk's map by section Y.
 */
@Mixin(ProtoChunk.class)
public abstract class ProtoChunkSparseMixin {
    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void maxy$readBlock(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (!ColumnSections.isSparse(self) || self.isOutsideBuildHeight(pos.getY())) {
            return;
        }

        LevelChunkSection section = ColumnSections.peek(self, SectionPos.blockToSectionCoord(pos.getY()));
        cir.setReturnValue(section == null || section.hasOnlyAir()
                ? Blocks.AIR.defaultBlockState()
                : section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }

    @Inject(method = "getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;", at = @At("HEAD"), cancellable = true)
    private void maxy$readFluid(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (!ColumnSections.isSparse(self) || self.isOutsideBuildHeight(pos.getY())) {
            return;
        }

        LevelChunkSection section = ColumnSections.peek(self, SectionPos.blockToSectionCoord(pos.getY()));
        cir.setReturnValue(section == null || section.hasOnlyAir()
                ? Fluids.EMPTY.defaultFluidState()
                : section.getFluidState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }

    @Inject(method = "setBlockState", at = @At("HEAD"), cancellable = true)
    private void maxy$noSectionForAir(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> cir) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        if (state.is(Blocks.AIR) && !self.isOutsideBuildHeight(pos.getY()) && ColumnSections.isSparse(self)
                && ColumnSections.peek(self, SectionPos.blockToSectionCoord(pos.getY())) == null) {
            cir.setReturnValue(state);
        }
    }

    @Inject(method = "markPosForPostprocessing", at = @At("HEAD"), cancellable = true)
    private void maxy$markSparse(BlockPos pos, CallbackInfo callbackInfo) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        Int2ObjectOpenHashMap<ShortList> map = ((ColumnSections.Host) self).maxy$postProcessing();
        if (map == null) {
            return;
        }

        if (!self.isOutsideBuildHeight(pos)) {
            add(map, SectionPos.blockToSectionCoord(pos.getY()), ProtoChunk.packOffsetCoordinates(pos));
        }
        callbackInfo.cancel();
    }

    /** {@code index} is the vanilla section index (Y - minSection). */
    @Inject(method = "addPackedPostProcess", at = @At("HEAD"), cancellable = true)
    private void maxy$addSparse(short packed, int index, CallbackInfo callbackInfo) {
        ChunkAccess self = (ChunkAccess) (Object) this;
        Int2ObjectOpenHashMap<ShortList> map = ((ColumnSections.Host) self).maxy$postProcessing();
        if (map == null) {
            return;
        }

        if (index >= 0 && index < self.getSectionsCount()) {
            add(map, self.getSectionYFromSectionIndex(index), packed);
        }
        callbackInfo.cancel();
    }

    private static void add(Int2ObjectOpenHashMap<ShortList> map, int sectionY, short packed) {
        synchronized (map) {
            map.computeIfAbsent(sectionY, y -> new ShortArrayList()).add(packed);
        }
    }
}
