package com.maxy.mixin;

import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.maxy.section.SectionRuntime;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * POI queries visit the POI sections of their height range, not every section of each column:
 * vanilla's {@code getInChunk} walks the whole build height, so each query cost O(height).
 *
 * <ul>
 *   <li>{@code getInRange} (and every query built on it: findClosest, find, take, getRandom, ...)
 *   only keeps records within {@code distance} of {@code pos}, so sections farther than that in Y
 *   are skipped; results and their order are vanilla's.</li>
 *   <li>{@code getInSquare} and {@code ensureLoadedAndValid} have no vertical bound in vanilla; inside
 *   a generate-on-read band (the portal exit search) they cover the band, otherwise the query's horizontal
 *   range (distance / offset) bounds the height too, as it does for getInRange. {@code getInChunk} has no
 *   position or range and is only reached from those (a debug accessor otherwise).</li>
 * </ul>
 */
@Mixin(PoiManager.class)
public abstract class PoiManagerMixin {
    @Shadow
    @Final
    private LongSet loadedChunks;

    @Inject(method = "getInRange", at = @At("HEAD"), cancellable = true)
    private void maxy$inRangeHeight(Predicate<Holder<PoiType>> type, BlockPos pos, int distance,
            PoiManager.Occupancy status, CallbackInfoReturnable<Stream<PoiRecord>> cir) {
        long limit = (long) distance * distance;
        cir.setReturnValue(this.maxy$inSquare(type, pos, distance, status, pos.getY() - distance, pos.getY() + distance)
                .filter(record -> record.getPos().distSqr(pos) <= (double) limit));
    }

    @Inject(method = "getInSquare", at = @At("HEAD"), cancellable = true)
    private void maxy$inSquareBand(Predicate<Holder<PoiType>> type, BlockPos pos, int distance,
            PoiManager.Occupancy status, CallbackInfoReturnable<Stream<PoiRecord>> cir) {
        // Inside a generate-on-read band the band; otherwise the query's own horizontal range stands for the vertical
        // one too (a cube of half-width distance, as getInRange's sphere), so the work follows the query, not the height.
        int[] band = SectionRuntime.generateOnReadBand();
        cir.setReturnValue(band != null
                ? this.maxy$inSquare(type, pos, distance, status, band[0], band[1])
                : this.maxy$inSquare(type, pos, distance, status, pos.getY() - distance, pos.getY() + distance));
    }

    @Inject(method = "ensureLoadedAndValid", at = @At("HEAD"), cancellable = true)
    private void maxy$ensureBand(LevelReader level, BlockPos pos, int offset, CallbackInfo ci) {
        int[] band = SectionRuntime.generateOnReadBand();
        ci.cancel();
        int[] sections = band != null
                ? this.maxy$sections(band[0], band[1])
                : this.maxy$sections(pos.getY() - offset, pos.getY() + offset);
        ChunkPos.rangeClosed(new ChunkPos(pos), Math.floorDiv(offset, 16)).forEach(chunk -> {
            boolean valid = IntStream.rangeClosed(sections[0], sections[1]).allMatch(y -> this.maxy$section(chunk, y)
                    .map(PoiSection.class::cast).map(this::maxy$isValid).orElse(false));
            if (!valid && this.loadedChunks.add(chunk.toLong())) {
                level.getChunk(chunk.x, chunk.z, ChunkStatus.EMPTY);
            }
        });
    }

    /** Vanilla's getInSquare over the sections of {@code [minY, maxY]} only, in vanilla's order. */
    private Stream<PoiRecord> maxy$inSquare(Predicate<Holder<PoiType>> type, BlockPos pos, int distance,
            PoiManager.Occupancy status, int minY, int maxY) {
        int[] sections = this.maxy$sections(minY, maxY);
        return ChunkPos.rangeClosed(new ChunkPos(pos), Math.floorDiv(distance, 16) + 1)
                .flatMap(chunk -> IntStream.rangeClosed(sections[0], sections[1]).boxed()
                        .map(y -> this.maxy$section(chunk, y))
                        .filter(Optional::isPresent)
                        .flatMap(section -> ((PoiSection) section.get()).getRecords(type, status)))
                .filter(record -> Math.abs(record.getPos().getX() - pos.getX()) <= distance
                        && Math.abs(record.getPos().getZ() - pos.getZ()) <= distance);
    }

    private int[] maxy$sections(int minY, int maxY) {
        LevelHeightAccessor height = ((SectionStorageAccessor) this).maxy$levelHeightAccessor();
        return new int[] {
                Math.max(height.getMinSection(), SectionPos.blockToSectionCoord(minY)),
                Math.min(height.getMaxSection() - 1, SectionPos.blockToSectionCoord(maxY))};
    }

    private Optional<Object> maxy$section(ChunkPos chunk, int sectionY) {
        return ((SectionStorageAccessor) this).maxy$getOrLoad(SectionPos.asLong(chunk.x, sectionY, chunk.z));
    }

    private boolean maxy$isValid(PoiSection section) {
        return ((PoiSectionAccessor) section).maxy$isValid();
    }
}
