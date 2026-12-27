package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluid;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "isPositionTickingWithEntitiesLoaded(J)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$gateScheduledTicks(long chunkKey, CallbackInfoReturnable<Boolean> cir) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
        if (runtime == null) {
            return;
        }

        cir.setReturnValue(runtime.isColumnBlockTicking(chunkKey));
    }

    @Inject(method = "shouldTickBlocksAt(J)Z", at = @At("HEAD"), cancellable = true)
    private void maxy$gateBlockTickingColumn(long chunkKey, CallbackInfoReturnable<Boolean> cir) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
        if (runtime != null) {
            cir.setReturnValue(runtime.isColumnBlockTicking(chunkKey));
        }
    }

    @Inject(
            method = "tickBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$gateScheduledBlockTick(BlockPos pos, Block block, CallbackInfo ci) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
        if (runtime == null) {
            return;
        }

        if (!runtime.isBlockTicking(SectionPos.asLong(pos))) {
            ci.cancel();
        }
    }

    @Inject(
            method = "tickFluid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/material/Fluid;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void maxy$gateScheduledFluidTick(BlockPos pos, Fluid fluid, CallbackInfo ci) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
        if (runtime == null) {
            return;
        }

        if (!runtime.isBlockTicking(SectionPos.asLong(pos))) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection[] maxy$sparseRandomTickSections(LevelChunk chunk) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return chunk.getSections();
        }

        SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
        if (runtime == null) {
            return chunk.getSections();
        }

        return runtime.getSectionsForRandomTick(chunk);
    }

    @Redirect(
            method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSectionYFromSectionIndex(I)I"))
    private int maxy$sparseRandomTickSectionY(LevelChunk chunk, int index) {
        if (Config.SECTION_LIFECYCLE_ENABLED.get()) {
            SectionRuntime runtime = SectionRuntime.get((ServerLevel) (Object) this);
            if (runtime != null) {
                int sectionY = runtime.getRandomTickSectionY(index);
                if (sectionY != Integer.MIN_VALUE) {
                    return sectionY;
                }
            }
        }

        return chunk.getMinSection() + index;
    }

    // TEMP measurement: absolute time of ServerLevel.tick (vanilla level tick, without the MaxY tick). Remove after.
    private long maxy$levelTickStart;

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void maxy$levelTickStart(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$levelTickStart = System.nanoTime();
        }
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"))
    private void maxy$levelTickEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.LEVEL_TICK_NANOS.addAndGet(System.nanoTime() - this.maxy$levelTickStart);
        }
    }

    // TEMP measurement: ServerLevel.unload (block entities and tick containers of an unloaded chunk). Remove after.
    private long maxy$levelUnloadStart;

    @Inject(method = "unload(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("HEAD"))
    private void maxy$levelUnloadStart(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$levelUnloadStart = System.nanoTime();
        }
    }

    @Inject(method = "unload(Lnet/minecraft/world/level/chunk/LevelChunk;)V", at = @At("RETURN"))
    private void maxy$levelUnloadEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.LEVEL_UNLOAD_NANOS.addAndGet(System.nanoTime() - this.maxy$levelUnloadStart);
        }
    }

    @Inject(method = "setDefaultSpawnPos(Lnet/minecraft/core/BlockPos;F)V", at = @At("TAIL"))
    private void maxy$syncSpawnViewOnDefaultSpawnChange(BlockPos pos, float angle, CallbackInfo ci) {
        if (!Config.p3Enabled()) {
            return;
        }
        ServerLevel self = (ServerLevel) (Object) this;
        if (!self.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)
                || com.maxy.section.generation.SectionWorldgenEntry.isTestFixture(self)) {
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(self);
        if (runtime != null) {
            runtime.syncSpawnView(pos, self.getGameRules().getInt(net.minecraft.world.level.GameRules.RULE_SPAWN_CHUNK_RADIUS));
        }
    }
}
