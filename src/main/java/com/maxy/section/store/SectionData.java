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
    private Map<BlockPos, CompoundTag> blockEntities;
    private Map<UUID, CompoundTag> entities;
    private List<CompoundTag> blockTicks;
    private List<CompoundTag> fluidTicks;
    private List<Short> postProcessing;
    private SectionStatus status;
    private SectionAccess access;
    private LevelChunkSection section;
    private byte[] blockLight;
    private byte[] skyLight;
    private boolean hasSkySourceDigest;
    private long skySourceDigest;
    private CompoundTag attachments;
    private boolean dirty;
    private boolean persisted;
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
        if (this.blockEntities == null) {
            this.blockEntities = new LinkedHashMap<>();
        }
        return this.blockEntities;
    }

    public void putBlockEntity(BlockPos pos, CompoundTag tag) {
        this.getBlockEntities().put(Objects.requireNonNull(pos, "pos"), Objects.requireNonNull(tag, "tag"));
    }

    public void clearBlockEntities() {
        if (this.blockEntities != null) {
            this.blockEntities.clear();
        }
    }

    public boolean hasBlockEntities() {
        return this.blockEntities != null && !this.blockEntities.isEmpty();
    }

    public Map<UUID, CompoundTag> getEntities() {
        if (this.entities == null) {
            this.entities = new LinkedHashMap<>();
        }
        return this.entities;
    }

    public void putEntity(UUID uuid, CompoundTag tag) {
        this.getEntities().put(Objects.requireNonNull(uuid, "uuid"), Objects.requireNonNull(tag, "tag"));
    }

    public void removeEntity(UUID uuid) {
        if (this.entities != null) {
            this.entities.remove(uuid);
        }
    }

    public boolean hasEntities() {
        return this.entities != null && !this.entities.isEmpty();
    }

    public void clearEntities() {
        if (this.entities != null) {
            this.entities.clear();
        }
    }

    public List<CompoundTag> getBlockTicks() {
        if (this.blockTicks == null) {
            this.blockTicks = new ArrayList<>();
        }
        return this.blockTicks;
    }

    public void setBlockTicks(List<CompoundTag> ticks) {
        if ((ticks == null || ticks.isEmpty()) && this.blockTicks == null) {
            return;
        }
        this.getBlockTicks().clear();
        if (ticks != null) {
            this.blockTicks.addAll(ticks);
        }
    }

    public void addBlockTick(CompoundTag tick) {
        this.getBlockTicks().add(Objects.requireNonNull(tick, "tick"));
    }

    public void putBlockTick(CompoundTag tick) {
        this.addBlockTick(tick);
    }

    public void clearBlockTicks() {
        if (this.blockTicks != null) {
            this.blockTicks.clear();
        }
    }

    public boolean hasBlockTicks() {
        return this.blockTicks != null && !this.blockTicks.isEmpty();
    }

    public List<CompoundTag> getFluidTicks() {
        if (this.fluidTicks == null) {
            this.fluidTicks = new ArrayList<>();
        }
        return this.fluidTicks;
    }

    public void setFluidTicks(List<CompoundTag> ticks) {
        if ((ticks == null || ticks.isEmpty()) && this.fluidTicks == null) {
            return;
        }
        this.getFluidTicks().clear();
        if (ticks != null) {
            this.fluidTicks.addAll(ticks);
        }
    }

    public void addFluidTick(CompoundTag tick) {
        this.getFluidTicks().add(Objects.requireNonNull(tick, "tick"));
    }

    public void putFluidTick(CompoundTag tick) {
        this.addFluidTick(tick);
    }

    public void clearFluidTicks() {
        if (this.fluidTicks != null) {
            this.fluidTicks.clear();
        }
    }

    public boolean hasFluidTicks() {
        return this.fluidTicks != null && !this.fluidTicks.isEmpty();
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

    public void setSkyLight(@Nullable byte[] skyLight) {
        this.skyLight = skyLight;
    }

    public void setSkyLight(@Nullable byte[] skyLight, long sourceDigest) {
        this.skyLight = skyLight;
        this.hasSkySourceDigest = skyLight != null;
        this.skySourceDigest = skyLight != null ? sourceDigest : 0L;
    }

    public void clearSkyLight() {
        this.skyLight = null;
        this.hasSkySourceDigest = false;
        this.skySourceDigest = 0L;
    }

    public boolean hasSkyLight() {
        return this.skyLight != null;
    }

    public boolean hasSkySourceDigest() {
        return this.hasSkySourceDigest;
    }

    public long getSkySourceDigest() {
        return this.skySourceDigest;
    }

    public List<Short> getPostProcessing() {
        if (this.postProcessing == null) {
            this.postProcessing = new ArrayList<>();
        }
        return this.postProcessing;
    }

    public void setPostProcessing(List<Short> positions) {
        if ((positions == null || positions.isEmpty()) && this.postProcessing == null) {
            return;
        }
        this.getPostProcessing().clear();
        if (positions != null) {
            this.postProcessing.addAll(positions);
        }
    }

    public void addPostProcessing(short position) {
        this.getPostProcessing().add(position);
    }

    public void clearPostProcessing() {
        if (this.postProcessing != null) {
            this.postProcessing.clear();
        }
    }

    public boolean hasPostProcessing() {
        return this.postProcessing != null && !this.postProcessing.isEmpty();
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

    public boolean isPersisted() {
        return this.persisted;
    }

    public void setPersisted(boolean persisted) {
        this.persisted = persisted;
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
                && !this.hasPostProcessing()
                && !this.hasAttachments();
    }
}
