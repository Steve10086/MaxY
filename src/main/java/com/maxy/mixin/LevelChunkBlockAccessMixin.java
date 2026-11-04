package com.maxy.mixin;

import com.maxy.MaxYMod;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkBlockAccessMixin {
    @Inject(
            method = "getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"))
    private void maxy$ensureBlockStateSection(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        maxy$ensureSection((LevelChunk) (Object) this, pos);
    }

    @Inject(
            method = "getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"))
    private void maxy$ensureFluidStateSection(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        maxy$ensureSection((LevelChunk) (Object) this, pos);
    }

    @Inject(
            method = "getFluidState(III)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"))
    private void maxy$ensureFluidStateSectionAt(
            int x, int y, int z, CallbackInfoReturnable<FluidState> cir) {
        maxy$ensureSection((LevelChunk) (Object) this, new BlockPos(x, y, z));
    }

    @Inject(
            method = "getBlockEntity(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/chunk/LevelChunk$EntityCreationType;)Lnet/minecraft/world/level/block/entity/BlockEntity;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$ensureBlockEntitySection(
            BlockPos pos,
            LevelChunk.EntityCreationType creationType,
            CallbackInfoReturnable<BlockEntity> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        SectionRuntime runtime = maxy$runtime(chunk);
        if (runtime == null) {
            return;
        }

        long sectionPos = SectionPos.asLong(pos);
        if (runtime.isSectionLoaded(sectionPos)) {
            return;
        }

        if (!SectionRuntime.tryBeginBlockEntityMaterialization()) {
            cir.setReturnValue(null);
            return;
        }

        try {
            maxy$ensureSection(runtime, sectionPos, pos);
        } finally {
            SectionRuntime.endBlockEntityMaterialization();
        }

        if (!runtime.isSectionLoaded(sectionPos)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"))
    private void maxy$ensureWriteSection(
            BlockPos pos,
            BlockState state,
            boolean isMoving,
            CallbackInfoReturnable<BlockState> cir) {
        maxy$ensureSection((LevelChunk) (Object) this, pos);
    }

    private static void maxy$ensureSection(LevelChunk chunk, BlockPos pos) {
        SectionRuntime runtime = maxy$runtime(chunk);
        if (runtime == null) {
            return;
        }

        long sectionPos = SectionPos.asLong(pos);
        if (runtime.isSectionLoaded(sectionPos)) {
            return;
        }

        maxy$ensureSection(runtime, sectionPos, pos);
    }

    private static SectionRuntime maxy$runtime(LevelChunk chunk) {
        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return null;
        }

        if (serverLevel.getServer() == null || !serverLevel.getServer().isSameThread()) {
            return null;
        }

        return SectionRuntime.get(serverLevel);
    }

    private static void maxy$ensureSection(SectionRuntime runtime, long sectionPos, BlockPos pos) {
        try {
            runtime.ensureSection(sectionPos, FullSectionStatus.FULL);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.debug(
                    "MaxY failed to ensure section {} while accessing {}",
                    SectionPos.of(pos),
                    pos,
                    exception);
        }
    }
}
