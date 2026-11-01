package com.maxy.section.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

public final class SectionStore {
    private final LinkedHashMap<Long, SectionData> sections = new LinkedHashMap<>();
    private final Map<Long, LinkedHashSet<Long>> byChunk = new LinkedHashMap<>();

    public SectionData get(long pos) {
        return this.sections.get(pos);
    }

    public SectionData getOrCreate(long pos, SectionStatus status) {
        SectionData data = this.sections.get(pos);
        if (data == null) {
            data = new SectionData(pos, status);
            this.sections.put(pos, data);
            this.index(pos);
        }

        return data;
    }

    public SectionData put(SectionData data) {
        Objects.requireNonNull(data, "data");
        SectionData previous = this.sections.put(data.getPos(), data);
        this.index(data.getPos());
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
