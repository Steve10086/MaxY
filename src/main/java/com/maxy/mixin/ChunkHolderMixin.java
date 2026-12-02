package com.maxy.mixin;

import java.util.List;

import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkHolder.class)
public abstract class ChunkHolderMixin {
    @Redirect(
            method = "broadcastChanges",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ChunkHolder$PlayerProvider;getPlayers(Lnet/minecraft/world/level/ChunkPos;Z)Ljava/util/List;"))
    private List<ServerPlayer> maxy$sendLightToAllTrackingPlayers(
            ChunkHolder.PlayerProvider provider,
            ChunkPos pos,
            boolean boundaryOnly) {
        return provider.getPlayers(pos, false);
    }

    @Shadow
    private boolean hasChangedSections;

    @Shadow
    @Final
    private it.unimi.dsi.fastutil.shorts.ShortSet[] changedBlocksPerSection;

    /** Pending block changes of a sparse holder by section Y; null for a dense holder (vanilla's per-height array). */
    @Unique
    private Int2ObjectOpenHashMap<ShortSet> maxy$changed;

    /** The changes being broadcast, as the compact arrays vanilla's loop runs over; null outside broadcastChanges. */
    @Unique
    private ShortSet[] maxy$sending;

    @Unique
    private int[] maxy$sendingY;

    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelHeightAccessor;getSectionsCount()I"))
    private int maxy$changedLength(LevelHeightAccessor accessor) {
        if (ColumnSections.sparseFor(accessor)) {
            this.maxy$changed = new Int2ObjectOpenHashMap<>();
            return 0;
        }
        return accessor.getSectionsCount();
    }

    @Inject(method = "blockChanged", at = @At("HEAD"), cancellable = true)
    private void maxy$blockChangedSparse(BlockPos pos, CallbackInfo callbackInfo) {
        if (this.maxy$changed == null) {
            return;
        }

        if (((ChunkHolder) (Object) this).getTickingChunk() != null) {
            this.maxy$changed.computeIfAbsent(SectionPos.blockToSectionCoord(pos.getY()), sectionY -> {
                this.hasChangedSections = true;
                return new ShortOpenHashSet();
            }).add(SectionPos.sectionRelativePos(pos));
        }
        callbackInfo.cancel();
    }

    /** Hands vanilla's broadcast loop the pending changes of a sparse holder as compact arrays, with their section Ys. */
    @Inject(method = "broadcastChanges", at = @At("HEAD"))
    private void maxy$beginBroadcast(LevelChunk chunk, CallbackInfo callbackInfo) {
        if (this.maxy$changed != null && this.hasChangedSections) {
            int count = this.maxy$changed.size();
            this.maxy$sending = new ShortSet[count];
            this.maxy$sendingY = new int[count];
            int slot = 0;
            for (Int2ObjectOpenHashMap.Entry<ShortSet> entry : this.maxy$changed.int2ObjectEntrySet()) {
                this.maxy$sendingY[slot] = entry.getIntKey();
                this.maxy$sending[slot++] = entry.getValue();
            }
            this.maxy$changed.clear();
        }
    }

    @Inject(method = "broadcastChanges", at = @At("RETURN"))
    private void maxy$endBroadcast(LevelChunk chunk, CallbackInfo callbackInfo) {
        this.maxy$sending = null;
        this.maxy$sendingY = null;
    }

    @Redirect(
            method = "broadcastChanges",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/server/level/ChunkHolder;changedBlocksPerSection:[Lit/unimi/dsi/fastutil/shorts/ShortSet;",
                    opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private ShortSet[] maxy$changedSets(ChunkHolder holder) {
        return this.maxy$sending != null ? this.maxy$sending : this.changedBlocksPerSection;
    }

    @Redirect(
            method = "broadcastChanges",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelHeightAccessor;getSectionYFromSectionIndex(I)I"))
    private int maxy$changedSectionY(LevelHeightAccessor accessor, int slot) {
        return this.maxy$sendingY != null ? this.maxy$sendingY[slot] : accessor.getSectionYFromSectionIndex(slot);
    }

    @Redirect(
            method = "broadcastChanges",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSection(I)Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private LevelChunkSection maxy$changedSection(LevelChunk chunk, int slot) {
        return this.maxy$sendingY != null ? ColumnSections.require(chunk, this.maxy$sendingY[slot]) : chunk.getSection(slot);
    }
}
