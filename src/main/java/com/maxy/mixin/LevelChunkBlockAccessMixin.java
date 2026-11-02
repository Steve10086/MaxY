package com.maxy.mixin;

import com.maxy.MaxYMod;
import com.maxy.section.DormantSectionHolder;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkBlockAccessMixin {
    @Inject(
            method = "getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$readDormantBlockState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        int index = maxy$dormantSectionIndex(chunk, pos.getY());
        if (index < 0) {
            return;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        cir.setReturnValue(runtime.getDormantBlockState(chunk, pos));
    }

    @Inject(
            method = "getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$readDormantFluidState(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        int index = maxy$dormantSectionIndex(chunk, pos.getY());
        if (index < 0) {
            return;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        cir.setReturnValue(runtime.getDormantFluidState(chunk, pos));
    }

    @Inject(
            method = "getFluidState(III)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$readDormantFluidStateAt(int x, int y, int z, CallbackInfoReturnable<FluidState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        int index = maxy$dormantSectionIndex(chunk, y);
        if (index < 0) {
            return;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        cir.setReturnValue(runtime.getDormantFluidState(chunk, new BlockPos(x, y, z)));
    }

    @Inject(
            method = "getBlockEntity(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/chunk/LevelChunk$EntityCreationType;)Lnet/minecraft/world/level/block/entity/BlockEntity;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$materializeDormantBlockEntity(
            BlockPos pos,
            LevelChunk.EntityCreationType creationType,
            CallbackInfoReturnable<BlockEntity> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        int index = maxy$dormantSectionIndex(chunk, pos.getY());
        if (index < 0) {
            return;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        if (!SectionRuntime.tryBeginBlockEntityMaterialization()) {
            cir.setReturnValue(null);
            return;
        }

        try {
            runtime.materializeSection(SectionPos.asLong(pos));
        } finally {
            SectionRuntime.endBlockEntityMaterialization();
        }

        LevelChunkSection section = chunk.getSection(index);
        if (((DormantSectionHolder) chunk).maxy$isDormantSection(index)
                || section == null
                || section.hasOnlyAir()) {
            cir.setReturnValue(null);
        }
    }

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"))
    private void maxy$materializeDormantSectionBeforeWrite(
            BlockPos pos, BlockState state, boolean isMoving, CallbackInfoReturnable<BlockState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        int sectionY = SectionPos.blockToSectionCoord(pos.getY());
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return;
        }

        DormantSectionHolder holder = (DormantSectionHolder) chunk;
        if (!holder.maxy$isDormantSection(index)) {
            return;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        runtime.materializeSection(SectionPos.asLong(pos));
        if (holder.maxy$isDormantSection(index)) {
            MaxYMod.LOGGER.debug(
                    "MaxY kept dormant section {} while writing {}; no stored section was available",
                    SectionPos.of(pos),
                    state);
        }
    }

    private static int maxy$dormantSectionIndex(LevelChunk chunk, int blockY) {
        int sectionY = SectionPos.blockToSectionCoord(blockY);
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return -1;
        }

        return ((DormantSectionHolder) chunk).maxy$isDormantSection(index) ? index : -1;
    }
}
