package com.maxy.section.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import javax.annotation.Nullable;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class SectionData {
    private final long pos;
    private final Map<BlockPos, CompoundTag> blockEntities = new LinkedHashMap<>();
    private final Map<UUID, CompoundTag> entities = new LinkedHashMap<>();
    private final List<CompoundTag> blockTicks = new ArrayList<>();
    private final List<CompoundTag> fluidTicks = new ArrayList<>();
    private final List<Short> postProcessing = new ArrayList<>();
    private SectionStatus status;
    private SectionAccess access;
    private LevelChunkSection section;
    private byte[] blockLight;
    private byte[] skyLight;
    private CompoundTag attachments;
    private boolean dirty;
    private long lastAccessTick;

    public SectionData(long pos, SectionStatus status) {
        this(pos, status, null);
    }

    public SectionData(long pos, SectionStatus status, SectionAccess access) {
        this.pos = pos;
        this.status = Objects.requireNonNull(status, "status");
        this.access = access;
    }

    public long getPos() {
        return this.pos;
    }

    public SectionStatus getStatus() {
        return this.status;
    }

    public void setStatus(SectionStatus status) {
        this.status = Objects.requireNonNull(status, "status");
    }

    public SectionAccess getAccess() {
        return this.access;
    }

    public void setAccess(SectionAccess access) {
        this.access = access;
    }

    public LevelChunkSection getSection() {
        return this.section;
    }

    public void setSection(LevelChunkSection section) {
        this.section = section;
    }

    public Map<BlockPos, CompoundTag> getBlockEntities() {
        return this.blockEntities;
    }

    public void putBlockEntity(BlockPos pos, CompoundTag tag) {
        this.blockEntities.put(Objects.requireNonNull(pos, "pos"), Objects.requireNonNull(tag, "tag"));
    }

    public void clearBlockEntities() {
        this.blockEntities.clear();
    }

    public boolean hasBlockEntities() {
        return !this.blockEntities.isEmpty();
    }

    public Map<UUID, CompoundTag> getEntities() {
        return this.entities;
    }

    public void putEntity(UUID uuid, CompoundTag tag) {
        this.entities.put(Objects.requireNonNull(uuid, "uuid"), Objects.requireNonNull(tag, "tag"));
    }

    public void removeEntity(UUID uuid) {
        this.entities.remove(uuid);
    }

    public boolean hasEntities() {
        return !this.entities.isEmpty();
    }

    public void clearEntities() {
        this.entities.clear();
    }

    public List<CompoundTag> getBlockTicks() {
        return this.blockTicks;
    }

    public void setBlockTicks(List<CompoundTag> ticks) {
        this.blockTicks.clear();
        if (ticks != null) {
            this.blockTicks.addAll(ticks);
        }
    }

    public void addBlockTick(CompoundTag tick) {
        this.blockTicks.add(Objects.requireNonNull(tick, "tick"));
    }

    public void putBlockTick(CompoundTag tick) {
        this.addBlockTick(tick);
    }

    public void clearBlockTicks() {
        this.blockTicks.clear();
    }

    public boolean hasBlockTicks() {
        return !this.blockTicks.isEmpty();
    }

    public List<CompoundTag> getFluidTicks() {
        return this.fluidTicks;
    }

    public void setFluidTicks(List<CompoundTag> ticks) {
        this.fluidTicks.clear();
        if (ticks != null) {
            this.fluidTicks.addAll(ticks);
        }
    }

    public void addFluidTick(CompoundTag tick) {
        this.fluidTicks.add(Objects.requireNonNull(tick, "tick"));
    }

    public void putFluidTick(CompoundTag tick) {
        this.addFluidTick(tick);
    }

    public void clearFluidTicks() {
        this.fluidTicks.clear();
    }

    public boolean hasFluidTicks() {
        return !this.fluidTicks.isEmpty();
    }

    @Nullable
    public byte[] getBlockLight() {
        return this.blockLight;
    }

    public void setBlockLight(byte[] blockLight) {
        this.blockLight = blockLight;
    }

    public void clearBlockLight() {
        this.blockLight = null;
    }

    public boolean hasBlockLight() {
        return this.blockLight != null;
    }

    @Nullable
    public byte[] getSkyLight() {
        return this.skyLight;
    }

    public void setSkyLight(byte[] skyLight) {
        this.skyLight = skyLight;
    }

    public void clearSkyLight() {
        this.skyLight = null;
    }

    public boolean hasSkyLight() {
        return this.skyLight != null;
    }

    public List<Short> getPostProcessing() {
        return this.postProcessing;
    }

    public void setPostProcessing(List<Short> positions) {
        this.postProcessing.clear();
        if (positions != null) {
            this.postProcessing.addAll(positions);
        }
    }

    public void addPostProcessing(short position) {
        this.postProcessing.add(position);
    }

    public void clearPostProcessing() {
        this.postProcessing.clear();
    }

    public boolean hasPostProcessing() {
        return !this.postProcessing.isEmpty();
    }

    public CompoundTag getAttachments() {
        if (this.attachments == null) {
            this.attachments = new CompoundTag();
        }

        return this.attachments;
    }

    public void setAttachments(CompoundTag attachments) {
        this.attachments = attachments;
    }

    public void clearAttachments() {
        this.attachments = null;
    }

    public boolean hasAttachments() {
        return this.attachments != null && !this.attachments.isEmpty();
    }

    public boolean isDirty() {
        return this.dirty;
    }

    public void setDirty(boolean dirty) {
        this.dirty = dirty;
    }

    public void markDirty() {
        this.dirty = true;
    }

    public void clearDirty() {
        this.dirty = false;
    }

    public long getLastAccessTick() {
        return this.lastAccessTick;
    }

    public void setLastAccessTick(long lastAccessTick) {
        this.lastAccessTick = lastAccessTick;
    }

    public void touch(long tick) {
        this.lastAccessTick = tick;
    }

    public boolean isEmpty() {
        if (this.access != null) {
            return this.access.isEmpty();
        }

        if (this.section != null && !this.section.hasOnlyAir()) {
            return false;
        }

        return !this.hasBlockEntities()
                && !this.hasEntities()
                && !this.hasBlockTicks()
                && !this.hasFluidTicks()
                && this.blockLight == null
                && this.skyLight == null
                && !this.hasPostProcessing()
                && !this.hasAttachments();
    }
}
