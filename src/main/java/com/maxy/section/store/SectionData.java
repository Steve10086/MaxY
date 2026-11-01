package com.maxy.section.store;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

public final class SectionData {
    private final long pos;
    private final Map<BlockPos, CompoundTag> blockEntities = new LinkedHashMap<>();
    private final Map<UUID, CompoundTag> entities = new LinkedHashMap<>();
    private SectionStatus status;
    private SectionAccess access;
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
        return this.access == null || this.access.isEmpty();
    }
}
