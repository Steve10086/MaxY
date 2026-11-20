package com.maxy.mixin;

import com.maxy.section.SectionLightStorageAccess;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageMixin implements SectionLightStorageAccess {
    @Shadow
    @Final
    private LongSet toRemove;

    @Shadow
    @Final
    protected LongSet changedSections;

    @Shadow
    @Final
    protected DataLayerStorageMap<?> updatingSectionData;

    @Shadow
    @Final
    private Long2ObjectMap<DataLayer> queuedSections;

    @Shadow
    protected volatile boolean hasInconsistencies;

    @Shadow
    protected abstract DataLayer getDataLayer(long sectionPos, boolean cached);

    @Inject(method = "getStoredLevel", at = @At("HEAD"), cancellable = true)
    private void maxy$guardMissingDataLayer(long levelPos, CallbackInfoReturnable<Integer> cir) {
        long sectionPos = SectionPos.blockToSection(levelPos);
        if (this.getDataLayer(sectionPos, true) == null) {
            cir.setReturnValue(0);
        }
    }

    @Inject(method = "setStoredLevel", at = @At("HEAD"), cancellable = true)
    private void maxy$guardMissingDataLayerWrite(long levelPos, int lightLevel, CallbackInfo ci) {
        long sectionPos = SectionPos.blockToSection(levelPos);
        if (this.getDataLayer(sectionPos, true) == null) {
            ci.cancel();
        }
    }

    @Shadow
    protected abstract void updateSectionStatus(long sectionPos, boolean isEmpty);

    @Shadow
    protected abstract void markSectionAndNeighborsAsAffected(long sectionPos);

    @Shadow
    protected abstract boolean storingLightForSection(long sectionPos);

    @Shadow
    protected abstract DataLayer createDataLayer(long sectionPos);

    /** Sky storage counts the column's top section with data here (vanilla's initializeSection calls it). */
    @Shadow
    protected abstract void onNodeAdded(long sectionPos);

    /** Sky sections MaxY loaded: they keep data until disabled or their column's light is off. */
    @Unique
    private final LongSet maxy$loadedSky = new LongOpenHashSet();

    @Inject(method = "updateSectionStatus", at = @At("HEAD"), cancellable = true)
    private void maxy$keepLoadedSkyData(long sectionPos, boolean isEmpty, CallbackInfo ci) {
        if (isEmpty && this.maxy$loadedSky.contains(sectionPos)) {
            ci.cancel();
        }
    }

    @Inject(method = "setLightEnabled", at = @At("HEAD"))
    private void maxy$releaseColumnSky(long columnPos, boolean enabled, CallbackInfo ci) {
        if (!enabled && !this.maxy$loadedSky.isEmpty()) {
            this.maxy$loadedSky.removeIf((long pos) -> SectionPos.getZeroNode(pos) == columnPos);
        }
    }

    @Inject(method = "updateSectionStatus", at = @At("TAIL"))
    private void maxy$restoreLayerWhenNonEmpty(long sectionPos, boolean isEmpty, CallbackInfo ci) {
        if (isEmpty) {
            return;
        }

        this.toRemove.remove(sectionPos);
        if (!this.storingLightForSection(sectionPos)) {
            this.updatingSectionData.setLayer(sectionPos, this.createDataLayer(sectionPos));
            this.onNodeAdded(sectionPos);
            this.changedSections.add(sectionPos);
            this.hasInconsistencies = true;
            this.markSectionAndNeighborsAsAffected(sectionPos);
        }
    }

    @Override
    public void maxy$disableSection(long sectionPos) {
        this.maxy$loadedSky.remove(sectionPos);
        this.updateSectionStatus(sectionPos, true);
        this.toRemove.add(sectionPos);
        this.hasInconsistencies = true;
        this.markSectionAndNeighborsAsAffected(sectionPos);
    }

    @Override
    public boolean maxy$hasQueuedData(long sectionPos) {
        return this.queuedSections.containsKey(sectionPos);
    }

    @Override
    public void maxy$enableSection(long sectionPos) {
        this.toRemove.remove(sectionPos);
        if ((Object) this instanceof SkyLightSectionStorage) {
            // A loaded section keeps sky data even when it is air: an unloaded section is not
            // open sky. Through vanilla's section state, so the layer and the top sections agree.
            this.maxy$loadedSky.add(sectionPos);
            this.updateSectionStatus(sectionPos, false);
        }
        if (!this.storingLightForSection(sectionPos)) {
            this.updatingSectionData.setLayer(sectionPos, this.createDataLayer(sectionPos));
            this.onNodeAdded(sectionPos);
            this.changedSections.add(sectionPos);
            this.hasInconsistencies = true;
            this.markSectionAndNeighborsAsAffected(sectionPos);
        }
    }
}
