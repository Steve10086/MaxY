package com.maxy.mixin.client;

import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's mesh builder snapshots a chunk's blocks from {@code getSections()}, which is empty for the sparse chunks of
 * MaxY's dimensions (nothing was ever meshed). The snapshot here is of the sections the chunk holds, by Y.
 */
@Mixin(targets = "net.minecraft.client.renderer.chunk.RenderChunk")
public abstract class RenderChunkSparseMixin {
    @Shadow
    @org.spongepowered.asm.mixin.Final
    LevelChunk wrapped;

    @Unique
    private Int2ObjectOpenHashMap<PalettedContainer<BlockState>> maxy$held;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void maxy$snapshotHeld(LevelChunk wrapped, CallbackInfo callbackInfo) {
        if (!ColumnSections.isSparse(wrapped)) {
            return;
        }
        Int2ObjectOpenHashMap<PalettedContainer<BlockState>> held = new Int2ObjectOpenHashMap<>();
        ColumnSections.forEach(wrapped, (sectionY, section) -> {
            if (!section.hasOnlyAir()) {
                held.put(sectionY, section.getStates().copy());
            }
        });
        this.maxy$held = held;
    }

    @Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
    private void maxy$heldState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (this.maxy$held == null) {
            return;
        }
        PalettedContainer<BlockState> states = this.maxy$held.get(SectionPos.blockToSectionCoord(pos.getY()));
        cir.setReturnValue(states == null ? Blocks.AIR.defaultBlockState() : states.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }
}
