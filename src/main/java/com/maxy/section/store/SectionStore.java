package com.maxy.section.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

import javax.annotation.Nullable;

import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;

public final class SectionStore {
    private final Long2ObjectLinkedOpenHashMap<SectionData> sections = new Long2ObjectLinkedOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongLinkedOpenHashSet> byChunk = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet missingSections = new LongOpenHashSet();
    private SectionStorage storage;
    private long storageLoadCount;
    /** Reads in flight ({@link #prefetch}), and those whose section was written meanwhile (their result is stale). */
    private final LongOpenHashSet prefetching = new LongOpenHashSet();
    private final LongOpenHashSet prefetchStale = new LongOpenHashSet();
    /** Finished reads, from the reader threads; data null when the read failed. */
    private final ConcurrentLinkedQueue<Prefetched> prefetched = new ConcurrentLinkedQueue<>();

    private record Prefetched(long pos, @Nullable Optional<SectionData> data) {
    }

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

    /**
     * Drops the note that {@code pos} has no saved data. The note only spares a storage lookup; once nothing looks at the
     * section any more it is kept for nothing (and, kept for every section a walk has been past, it grows with the walk).
     */
    public boolean forgetMissing(long pos) {
        return this.missingSections.remove(pos);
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
        result.setPersisted(true);
        this.missingSections.remove(pos);
        this.sections.put(pos, result);
        this.index(pos);
        return result;
    }

    /**
     * Starts reading {@code pos} from storage off the server thread, unless its data is in memory or
     * known missing (or there is no storage): then false, and {@link #load} answers at once.
     */
    public boolean prefetch(long pos) {
        SectionStorage currentStorage = this.storage;
        if (currentStorage == null || this.sections.containsKey(pos) || this.missingSections.contains(pos)) {
            return false;
        }
        if (!currentStorage.mayHaveSection(pos)) {
            this.missingSections.add(pos);
            return false;
        }
        if (this.prefetching.add(pos)) {
            this.storageLoadCount++;
            currentStorage.loadAsync(pos).whenComplete((data, error) ->
                    this.prefetched.add(new Prefetched(pos, error == null ? data : null)));
        }
        return true;
    }

    /**
     * Server thread: the finished reads. Each one {@code wanted} still asks for is kept as
     * {@link #load} would keep it, then handed to {@code ready}; the rest are dropped. A read whose
     * section was written while it ran, or that failed, is not kept: {@code ready} gets it anyway,
     * and {@link #load} reads it again.
     */
    public void drainPrefetched(LongPredicate wanted, LongConsumer ready) {
        for (Prefetched done = this.prefetched.poll(); done != null; done = this.prefetched.poll()) {
            long pos = done.pos();
            this.prefetching.remove(pos);
            boolean stale = this.prefetchStale.remove(pos);
            if (!wanted.test(pos)) {
                continue;
            }
            if (!stale && done.data() != null && !this.sections.containsKey(pos) && !this.missingSections.contains(pos)) {
                if (done.data().isEmpty()) {
                    this.missingSections.add(pos);
                } else {
                    SectionData data = done.data().get();
                    data.setPersisted(true);
                    this.sections.put(pos, data);
                    this.index(pos);
                }
            }
            ready.accept(pos);
        }
    }

    /** A write to {@code pos}: a read of it in flight is stale. */
    private void touched(long pos) {
        if (this.prefetching.contains(pos)) {
            this.prefetchStale.add(pos);
        }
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
        data.setPersisted(true);
        data.clearDirty();
        return true;
    }

    public int saveDirty() {
        if (this.storage == null) {
            return 0;
        }

        int saved = 0;
        for (SectionData data : new ArrayList<>(this.sections.values())) {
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
        SectionData data = this.sections.get(pos);
        SectionStorage currentStorage = this.storage;
        if (currentStorage != null
                && (data == null || data.isPersisted())
                && !currentStorage.delete(pos)) {
            return false;
        }

        this.remove(pos);
        this.missingSections.add(pos);
        this.touched(pos);
        return true;
    }

    /**
     * The section's data, loaded from storage when it is only on disk; new data only for a section
     * with none. Creating it over saved data lost the saved blocks: an entity extracted into a
     * section that was unloaded (in memory: nothing) wrote an entity-only record over them.
     */
    public SectionData getOrCreate(long pos, SectionStatus status) {
        SectionData data = this.load(pos);
        if (data == null) {
            data = new SectionData(pos, status);
            this.sections.put(pos, data);
            this.index(pos);
            this.touched(pos);
        }

        this.missingSections.remove(pos);
        return data;
    }

    public SectionData put(SectionData data) {
        Objects.requireNonNull(data, "data");
        SectionData previous = this.sections.put(data.getPos(), data);
        this.touched(data.getPos());
        this.index(data.getPos());
        this.missingSections.remove(data.getPos());
        return previous;
    }

    public SectionData remove(long pos) {
        SectionData removed = this.sections.remove(pos);
        this.unindex(pos);
        this.touched(pos);
        return removed;
    }

    public void forEach(BiConsumer<Long, SectionData> consumer) {
        Objects.requireNonNull(consumer, "consumer");
        for (Long2ObjectMap.Entry<SectionData> entry : this.sections.long2ObjectEntrySet()) {
            consumer.accept(entry.getLongKey(), entry.getValue());
        }
    }

    public void forEachByChunk(long chunkKey, Consumer<SectionData> consumer) {
        LongSet positions = this.byChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return;
        }
        for (LongIterator iterator = positions.iterator(); iterator.hasNext();) {
            SectionData data = this.sections.get(iterator.nextLong());
            if (data != null) {
                consumer.accept(data);
            }
        }
    }

    public List<SectionData> getByChunk(long chunkKey) {
        LongSet positions = this.byChunk.get(chunkKey);
        if (positions == null || positions.isEmpty()) {
            return List.of();
        }

        List<SectionData> result = new ArrayList<>(positions.size());
        for (LongIterator iterator = positions.iterator(); iterator.hasNext();) {
            SectionData data = this.sections.get(iterator.nextLong());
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
        this.byChunk.computeIfAbsent(SectionPosKey.chunkKey(pos), key -> new LongLinkedOpenHashSet()).add(pos);
    }

    private void unindex(long pos) {
        long chunkKey = SectionPosKey.chunkKey(pos);
        LongSet positions = this.byChunk.get(chunkKey);
        if (positions == null) {
            return;
        }

        positions.remove(pos);
        if (positions.isEmpty()) {
            this.byChunk.remove(chunkKey);
        }
    }
}
