package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.client.SodiumSections;
import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Sodium and the sparse client chunks of MaxY's dimension types (ClientSparse): its render sections follow the
 * sections a chunk holds, not every Y of the dimension, and its section reads go through {@link SodiumSections}.
 * Skipped when Sodium is not installed.
 */
public final class SodiumSparseMixin {
    private SodiumSparseMixin() {
    }

    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
    public abstract static class Manager {
        @Shadow
        private ClientLevel level;

        @Shadow
        private Long2ReferenceMap<?> sectionByPosition;

        @Shadow
        public abstract void onSectionAdded(int x, int y, int z);

        @Shadow
        public abstract void onSectionRemoved(int x, int y, int z);

        /** A chunk is added: render sections for the sections it holds (vanilla: one per Y of the dimension). */
        @Inject(method = "onChunkAdded", at = @At("HEAD"), cancellable = true)
        private void maxy$addHeldSections(int x, int z, CallbackInfo callbackInfo) {
            LevelChunk chunk = this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
            if (chunk == null || !ColumnSections.isSparse(chunk)) {
                return;
            }
            for (int sectionY : ColumnSections.table(chunk).ys()) {
                this.onSectionAdded(x, sectionY, z);
            }
            callbackInfo.cancel();
        }

        /** A chunk is removed: the render sections of the column that were created (the chunk itself may be gone). */
        @Inject(method = "onChunkRemoved", at = @At("HEAD"), cancellable = true)
        private void maxy$removeRenderedSections(int x, int z, CallbackInfo callbackInfo) {
            int[] rendered = SodiumSections.renderedSections(x, z);
            if (rendered == null) {
                return;
            }
            for (int sectionY : rendered) {
                this.onSectionRemoved(x, sectionY, z);
            }
            callbackInfo.cancel();
        }

        @Inject(method = "onSectionAdded", at = @At("HEAD"))
        private void maxy$recordAdded(int x, int y, int z, CallbackInfo callbackInfo) {
            SodiumSections.manager = this;
            LevelChunk chunk = this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
            if (chunk != null && ColumnSections.isSparse(chunk)) {
                SodiumSections.rendered(x, z, y);
            }
        }

        @Inject(method = "onSectionRemoved", at = @At("HEAD"))
        private void maxy$recordRemoved(int x, int y, int z, CallbackInfo callbackInfo) {
            SodiumSections.unrendered(x, z, y);
        }

        /**
         * A section that arrives after its chunk was added has no render section yet: create it. A section the chunk
         * no longer holds (the server unloaded it) loses its render section, so they follow the held sections.
         */
        @Inject(method = "scheduleRebuild", at = @At("HEAD"), cancellable = true)
        private void maxy$followHeldSections(int x, int y, int z, boolean important, CallbackInfo callbackInfo) {
            LevelChunk chunk = this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
            if (chunk == null || !ColumnSections.isSparse(chunk)) {
                return;
            }
            boolean rendered = this.sectionByPosition.containsKey(SectionPos.asLong(x, y, z));
            boolean held = ColumnSections.peek(chunk, y) != null;
            if (held && !rendered) {
                SodiumSections.noteLate(x, y, z, true);
                this.onSectionAdded(x, y, z);
            } else if (rendered && !held) {
                SodiumSections.noteLate(x, y, z, false);
                this.onSectionRemoved(x, y, z);
                callbackInfo.cancel();
            }
        }

        @Redirect(method = "onSectionAdded", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
        private LevelChunkSection[] maxy$sections(ChunkAccess chunk) {
            return SodiumSections.sections(chunk);
        }

        @Redirect(method = "onSectionAdded", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/ClientLevel;getSectionIndexFromSectionY(I)I"))
        private int maxy$index(ClientLevel level, int sectionY) {
            return SodiumSections.index(level, sectionY);
        }
    }

    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
    public abstract static class Slice {
        @Redirect(method = "prepare", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
        private static LevelChunkSection[] maxy$sections(LevelChunk chunk) {
            return SodiumSections.sections(chunk);
        }

        @Redirect(method = "prepare", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/Level;getSectionIndexFromSectionY(I)I"))
        private static int maxy$index(net.minecraft.world.level.Level level, int sectionY) {
            return SodiumSections.index(level, sectionY);
        }
    }

    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSectionCache", remap = false)
    public abstract static class Cache {
        @Redirect(method = "clone", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
        private LevelChunkSection[] maxy$sections(LevelChunk chunk) {
            return SodiumSections.sections(chunk);
        }

        @Redirect(method = "clone", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/Level;getSectionIndexFromSectionY(I)I"))
        private int maxy$index(net.minecraft.world.level.Level level, int sectionY) {
            return SodiumSections.index(level, sectionY);
        }
    }

    /**
     * Sodium walks from the camera's section to the next render section, one face at a time. A sparse column has render
     * sections only for the sections it holds, so a far-ring section that lies beyond sections that do not exist is never
     * reached: held, built and not drawn. After the walk, the held sections beyond the full rings that it did not reach
     * and that are in the frustum and range are visited too.
     */
    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller", remap = false)
    public abstract static class Culler {
        @Shadow
        private Long2ReferenceMap<?> sections;

        @Inject(method = "findVisible", at = @At("RETURN"))
        private void maxy$visitUnreached(@Coerce Object visitor, @Coerce Object viewport, float searchDistance,
                boolean useOcclusionCulling, int frame, CallbackInfo callbackInfo) {
            SodiumSections.visitUnreached(this.sections, visitor, viewport, searchDistance, frame);
        }
    }
}
