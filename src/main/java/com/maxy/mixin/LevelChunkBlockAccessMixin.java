package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.section.FullSectionStatus;
import com.maxy.section.SectionRuntime;
import com.maxy.section.SectionTable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.FluidState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkBlockAccessMixin {
    /**
     * A sparse chunk holds sections only where they exist (ColumnSections): a read at a Y it holds none of is air
     * and allocates nothing. Vanilla's own read indexes the array a sparse chunk does not have.
     */
    @Inject(
            method = "getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$ensureBlockStateSection(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        maxy$ensureSection(chunk, pos);
        SectionTable table = ((com.maxy.section.ColumnSections.Host) chunk).maxy$table();
        if (table == null || chunk.getLevel().isDebug()) {
            return;
        }

        LevelChunkSection section = table.get(SectionPos.blockToSectionCoord(pos.getY()));
        cir.setReturnValue(section == null || section.hasOnlyAir()
                ? (chunk.isOutsideBuildHeight(pos.getY()) ? Blocks.VOID_AIR.defaultBlockState() : Blocks.AIR.defaultBlockState())
                : section.getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }

    @Inject(
            method = "getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$ensureFluidStateSection(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        maxy$ensureSection(chunk, pos);
        maxy$sparseFluid(chunk, pos.getX(), pos.getY(), pos.getZ(), cir);
    }

    @Inject(
            method = "getFluidState(III)Lnet/minecraft/world/level/material/FluidState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$ensureFluidStateSectionAt(
            int x, int y, int z, CallbackInfoReturnable<FluidState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        maxy$ensureSection(chunk, new BlockPos(x, y, z));
        maxy$sparseFluid(chunk, x, y, z, cir);
    }

    private static void maxy$sparseFluid(LevelChunk chunk, int x, int y, int z, CallbackInfoReturnable<FluidState> cir) {
        SectionTable table = ((com.maxy.section.ColumnSections.Host) chunk).maxy$table();
        if (table == null) {
            return;
        }

        LevelChunkSection section = table.get(SectionPos.blockToSectionCoord(y));
        cir.setReturnValue(section == null || section.hasOnlyAir()
                ? Fluids.EMPTY.defaultFluidState()
                : section.getFluidState(x & 15, y & 15, z & 15));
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
            runtime.touchSectionAccess(sectionPos);
            return;
        }

        if (!SectionRuntime.tryBeginBlockEntityMaterialization()) {
            cir.setReturnValue(null);
            cir.cancel();
            return;
        }

        try {
            if (!maxy$ensureSectionReady(chunk, pos)) {
                cir.setReturnValue(null);
                cir.cancel();
            }
        } finally {
            SectionRuntime.endBlockEntityMaterialization();
        }
    }

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$ensureWriteSection(
            BlockPos pos,
            BlockState state,
            boolean isMoving,
            CallbackInfoReturnable<BlockState> cir) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (!maxy$ensureSectionReady(chunk, pos, true)) {
            // Not generated yet: keep the write and replay it once the section is loaded, instead
            // of letting generation swallow it (portals, the End podium, commands).
            SectionRuntime pendingRuntime = maxy$runtime(chunk);
            if (pendingRuntime != null) {
                pendingRuntime.recordPendingWorldWrite(pos, state);
            }
            cir.setReturnValue(null);
            cir.cancel();
            return;
        }

        SectionRuntime runtime = maxy$runtime(chunk);
        if (runtime != null) {
            runtime.markSectionDirty(SectionPos.asLong(pos));
        }
    }

    private static void maxy$ensureSection(LevelChunk chunk, BlockPos pos) {
        maxy$ensureSectionReady(chunk, pos, false);
    }

    private static boolean maxy$ensureSectionReady(LevelChunk chunk, BlockPos pos) {
        return maxy$ensureSectionReady(chunk, pos, false);
    }

    private static boolean maxy$ensureSectionReady(LevelChunk chunk, BlockPos pos, boolean write) {
        SectionRuntime runtime = maxy$runtime(chunk);
        if (runtime == null) {
            return true;
        }

        if (runtime.getColumnStore(chunk.getPos().toLong()) == null) {
            return true;
        }

        long sectionPos = SectionPos.asLong(pos);
        if (runtime.isSectionLoaded(sectionPos)) {
            runtime.touchSectionAccess(sectionPos);
            return true;
        }


        // Vanilla's setBlock reads the chunk with require=true: the write waits for the section (saved data or
        // generation) and lands in it. Only a timeout keeps the write for later (maxy$ensureWriteSection).
        if (write) {
            return runtime.loadForWrite(sectionPos);
        }

        if (!write && runtime.isAwaitingGeneration(sectionPos)) {
            return SectionRuntime.generatesOnRead(pos.getY()) && runtime.generateNow(sectionPos);
        }
        if (SectionRuntime.generatesOnRead(pos.getY())) {
            return runtime.generateNow(sectionPos);
        }
        return runtime.isBlockAccessReady(sectionPos);
    }

    private static SectionRuntime maxy$runtime(LevelChunk chunk) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return null;
        }

        if (!(chunk.getLevel() instanceof ServerLevel serverLevel)) {
            return null;
        }

        if (serverLevel.getServer() == null || !serverLevel.getServer().isSameThread()) {
            return null;
        }

        return SectionRuntime.get(serverLevel);
    }

}
