package com.maxy.section.store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;

import javax.annotation.Nullable;

import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

public final class SectionStore {
    private final LinkedHashMap<Long, SectionData> sections = new LinkedHashMap<>();
    private final Map<Long, LinkedHashSet<Long>> byChunk = new LinkedHashMap<>();
    private final Set<Long> missingSections = new HashSet<>();
    private SectionStorage storage;
    private long storageLoadCount;

    public SectionStore() {
        this(null);
    }

    public SectionStore(SectionStorage storage) {
        this.storage = storage;
    }

    @Nullable
    public SectionStorage getStorage() {
        return this.storage;
    }

    public void attachStorage(SectionStorage storage) {
        this.storage = storage;
    }

    public SectionData get(long pos) {
        return this.sections.get(pos);
    }

    public boolean isKnownMissing(long pos) {
        return this.missingSections.contains(pos);
    }

    public long getStorageLoadCount() {
        return this.storageLoadCount;
    }

    @Nullable
    public SectionData load(long pos) {
        SectionData data = this.sections.get(pos);
        if (data != null) {
            return data;
        }

        if (this.missingSections.contains(pos)) {
            return null;
        }

        SectionStorage currentStorage = this.storage;
        if (currentStorage == null) {
            return null;
        }

        this.storageLoadCount++;
        Optional<SectionData> loaded = currentStorage.load(pos);
        if (loaded.isEmpty()) {
            this.missingSections.add(pos);
            return null;
        }

        SectionData result = loaded.get();
        this.missingSections.remove(pos);
        this.sections.put(pos, result);
        this.index(pos);
        return result;
    }

    public boolean save(long pos) {
        return this.save(pos, false);
    }

    public boolean save(long pos, boolean force) {
        SectionData data = this.sections.get(pos);
        if (data == null || (!force && !data.isDirty())) {
            return false;
        }

        SectionStorage currentStorage = this.storage;
        if (currentStorage == null || !currentStorage.save(pos, data)) {
            return false;
        }

        this.missingSections.remove(pos);
        data.clearDirty();
        return true;
    }

    public int saveDirty() {
        if (this.storage == null) {
            return 0;
        }

        int saved = 0;
        for (SectionData data : List.copyOf(this.sections.values())) {
            if (data.isDirty() && this.save(data.getPos())) {
                saved++;
            }
        }

        return saved;
    }

    public boolean flush() {
        SectionStorage currentStorage = this.storage;
        return currentStorage == null || currentStorage.flush();
    }

    public boolean delete(long pos) {
        SectionStorage currentStorage = this.storage;
        if (currentStorage != null && !currentStorage.delete(pos)) {
            return false;
        }

        this.remove(pos);
        this.missingSections.add(pos);
        return true;
    }

    public SectionData getOrCreate(long pos, SectionStatus status) {
        SectionData data = this.sections.get(pos);
        if (data == null) {
            data = new SectionData(pos, status);
            this.sections.put(pos, data);
            this.index(pos);
        }

        this.missingSections.remove(pos);
        return data;
    }

    public SectionData put(SectionData data) {
        Objects.requireNonNull(data, "data");
        SectionData previous = this.sections.put(data.getPos(), data);
        this.index(data.getPos());
        this.missingSections.remove(data.getPos());
        return previous;
    }

    public SectionData remove(long pos) {
        SectionData removed = this.sections.remove(pos);
        this.unindex(pos);
        return removed;
    }

    public void forEach(BiConsumer<Long, SectionData> consumer) {
        Objects.requireNonNull(consumer, "consumer");
        this.sections.forEach(consumer);
    }

    public List<SectionData> getByChunk(long chunkKey) {
        Set<Long> positions = this.byChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return List.of();
        }

        List<SectionData> result = new ArrayList<>(positions.size());
        for (long pos : positions) {
            SectionData data = this.sections.get(pos);
            if (data != null) {
                result.add(data);
            }
        }

        return List.copyOf(result);
    }

    public int chunkCount() {
        return this.byChunk.size();
    }

    public void markDirty(long pos) {
        SectionData data = this.sections.get(pos);
        if (data != null) {
            data.markDirty();
        }
    }

    public int dirtyCount() {
        int count = 0;
        for (SectionData data : this.sections.values()) {
            if (data.isDirty()) {
                count++;
            }
        }

        return count;
    }

    public int size() {
        return this.sections.size();
    }

    public void clear() {
        this.sections.clear();
        this.byChunk.clear();
        this.missingSections.clear();
    }

    public List<SectionData> getDirtySections() {
        List<SectionData> dirty = new ArrayList<>();
        for (SectionData data : this.sections.values()) {
            if (data.isDirty()) {
                dirty.add(data);
            }
        }

        return List.copyOf(dirty);
    }

    private void index(long pos) {
        this.byChunk.computeIfAbsent(SectionPosKey.chunkKey(pos), key -> new LinkedHashSet<>()).add(pos);
    }

    private void unindex(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        Set<Long> positions = this.byChunk.get(chunkKey);
        if (positions == null) {
            return;
        }

        positions.remove(pos);
        if (positions.isEmpty()) {
            this.byChunk.remove(chunkKey);
        }
    }
}
