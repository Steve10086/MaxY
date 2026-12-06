package com.maxy.mixin.client;

import com.maxy.section.ColumnSections;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's render section grid has one layer per Y of the dimension: a level a million blocks high gets sixty thousand
 * layers of render sections whatever the view distance. In MaxY's dimensions the vertical grid is a window of the view
 * distance around the camera instead (the same wrap-around as the horizontal axes). A level lower than the window keeps
 * the vanilla grid.
 */
@Mixin(ViewArea.class)
public abstract class ViewAreaWindowMixin {
    @Shadow
    protected Level level;

    @Shadow
    protected int sectionGridSizeX;

    @Shadow
    protected int sectionGridSizeY;

    @Shadow
    protected int sectionGridSizeZ;

    @Shadow
    public SectionRenderDispatcher.RenderSection[] sections;

    @Shadow
    private int getSectionIndex(int x, int y, int z) {
        throw new AssertionError();
    }

    @Unique
    private boolean maxy$windowed;

    @Inject(method = "setViewDistance", at = @At("RETURN"))
    private void maxy$windowGrid(int renderDistanceChunks, CallbackInfo callbackInfo) {
        int window = renderDistanceChunks * 2 + 1;
        this.maxy$windowed = ColumnSections.sparseFor(this.level) && window < this.level.getSectionsCount();
        if (this.maxy$windowed) {
            this.sectionGridSizeY = window;
        }
    }

    @Inject(method = "repositionCamera", at = @At("HEAD"), cancellable = true)
    private void maxy$repositionWindow(double viewEntityX, double viewEntityZ, CallbackInfo callbackInfo) {
        if (!this.maxy$windowed) {
            return;
        }
        int x = Mth.ceil(viewEntityX);
        int z = Mth.ceil(viewEntityZ);
        int cameraSectionY = SectionPos.blockToSectionCoord(Mth.floor(Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().y));
        int baseY = cameraSectionY - this.sectionGridSizeY / 2;
        for (int i = 0; i < this.sectionGridSizeX; i++) {
            int width = this.sectionGridSizeX * 16;
            int originX = x - 8 - width / 2;
            originX += Math.floorMod(i * 16 - originX, width);
            for (int k = 0; k < this.sectionGridSizeZ; k++) {
                int depth = this.sectionGridSizeZ * 16;
                int originZ = z - 8 - depth / 2;
                originZ += Math.floorMod(k * 16 - originZ, depth);
                for (int j = 0; j < this.sectionGridSizeY; j++) {
                    int originY = (baseY + Math.floorMod(j - baseY, this.sectionGridSizeY)) * 16;
                    SectionRenderDispatcher.RenderSection section = this.sections[this.getSectionIndex(i, j, k)];
                    BlockPos origin = section.getOrigin();
                    if (originX != origin.getX() || originY != origin.getY() || originZ != origin.getZ()) {
                        section.setOrigin(originX, originY, originZ);
                    }
                }
            }
        }
        callbackInfo.cancel();
    }

    @Inject(method = "setDirty", at = @At("HEAD"), cancellable = true)
    private void maxy$setDirtyInWindow(int sectionX, int sectionY, int sectionZ, boolean reRenderOnMainThread, CallbackInfo callbackInfo) {
        if (!this.maxy$windowed) {
            return;
        }
        SectionRenderDispatcher.RenderSection section = this.maxy$sectionAt(sectionX, sectionY, sectionZ);
        if (section != null) {
            section.setDirty(reRenderOnMainThread);
        }
        callbackInfo.cancel();
    }

    @Inject(method = "getRenderSectionAt", at = @At("HEAD"), cancellable = true)
    private void maxy$renderSectionInWindow(BlockPos pos, CallbackInfoReturnable<SectionRenderDispatcher.RenderSection> cir) {
        if (this.maxy$windowed) {
            cir.setReturnValue(this.maxy$sectionAt(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getY()),
                    SectionPos.blockToSectionCoord(pos.getZ())));
        }
    }

    /** The render section of a section position, or null when it is outside the dimension or the camera's window. */
    @Unique
    private SectionRenderDispatcher.RenderSection maxy$sectionAt(int sectionX, int sectionY, int sectionZ) {
        if (sectionY < this.level.getMinSection() || sectionY >= this.level.getMaxSection()) {
            return null;
        }
        int i = Math.floorMod(sectionX, this.sectionGridSizeX);
        int j = Math.floorMod(sectionY, this.sectionGridSizeY);
        int k = Math.floorMod(sectionZ, this.sectionGridSizeZ);
        SectionRenderDispatcher.RenderSection section = this.sections[this.getSectionIndex(i, j, k)];
        return section.getOrigin().getY() == sectionY * 16 ? section : null;
    }
}
