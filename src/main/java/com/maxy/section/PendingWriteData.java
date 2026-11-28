package com.maxy.section;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import com.maxy.section.generation.VanillaSectionDeferredWriteBus;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus.DeferredWrite;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus.Snapshot;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * The cross-section writes a feature made into sections that were not generated yet (or were generated
 * and unloaded), saved with the level. Each write waits for its target section: the section applies it
 * when it gets its FEATURES, or when it loads if it is already generated (late writes). A column that
 * unloads keeps its writes; dropping them lost the parts of a tree or spike that crossed into a section
 * not generated at that time.
 */
public final class PendingWriteData extends SavedData {
    public static final String NAME = "maxy_deferred_writes";
    public static final SavedData.Factory<PendingWriteData> FACTORY =
            new SavedData.Factory<>(PendingWriteData::new, PendingWriteData::load, null);

    private static final String PENDING_TAG = "pending";
    static final String LATE_TAG = "late";
    private static final String COMPLETED_TAG = "completed";
    private static final String NEXT_SEQUENCE_TAG = "next_sequence";
    private static final String SECTION_TAG = "section";
    private static final String WRITES_TAG = "writes";
    private static final String POS_TAG = "pos";
    private static final String STATE_TAG = "state";
    private static final String BLOCK_ENTITY_TAG = "block_entity";
    private static final String SEQUENCE_TAG = "sequence";
    private static final String SOURCE_TAG = "source";

    @Nullable
    private VanillaSectionDeferredWriteBus bus;
    @Nullable
    private Snapshot loaded;

    private PendingWriteData() {
    }

    /** Binds the level's bus: a save writes its current state. */
    public void bind(VanillaSectionDeferredWriteBus bus) {
        this.bus = bus;
    }

    /** Hands the state read from disk to the bus (once, when the level loads). */
    public void restoreInto(VanillaSectionDeferredWriteBus bus) {
        restoreInto(bus, false);
    }

    /** With {@code parkLate}, the late writes wait for the level's store (see VanillaSectionDeferredWriteBus#parkColumn). */
    public void restoreInto(VanillaSectionDeferredWriteBus bus, boolean parkLate) {
        if (this.loaded != null) {
            bus.restore(this.loaded, parkLate);
            this.loaded = null;
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (this.bus == null) {
            return tag;
        }
        Snapshot snapshot = this.bus.snapshot();
        writeSections(tag, PENDING_TAG, snapshot.pending());
        writeSections(tag, LATE_TAG, snapshot.late());
        long[] completed = new long[snapshot.completed().size()];
        int index = 0;
        for (long section : snapshot.completed()) {
            completed[index++] = section;
        }
        tag.putLongArray(COMPLETED_TAG, completed);
        tag.putLong(NEXT_SEQUENCE_TAG, snapshot.nextSequence());
        return tag;
    }

    private static PendingWriteData load(CompoundTag tag, HolderLookup.Provider registries) {
        PendingWriteData data = new PendingWriteData();
        HolderGetter<Block> blocks = registries.lookupOrThrow(Registries.BLOCK);
        LongOpenHashSet completed = new LongOpenHashSet();
        for (long section : tag.getLongArray(COMPLETED_TAG)) {
            completed.add(section);
        }
        data.loaded = new Snapshot(
                readSections(tag, PENDING_TAG, blocks),
                readSections(tag, LATE_TAG, blocks),
                completed,
                tag.getLong(NEXT_SEQUENCE_TAG));
        return data;
    }

    static void writeSections(CompoundTag tag, String key, Map<Long, List<DeferredWrite>> sections) {
        ListTag list = new ListTag();
        for (Map.Entry<Long, List<DeferredWrite>> entry : sections.entrySet()) {
            ListTag writes = new ListTag();
            for (DeferredWrite write : entry.getValue()) {
                writes.add(writeOf(write));
            }
            CompoundTag section = new CompoundTag();
            section.putLong(SECTION_TAG, entry.getKey());
            section.put(WRITES_TAG, writes);
            list.add(section);
        }
        tag.put(key, list);
    }

    private static CompoundTag writeOf(DeferredWrite write) {
        CompoundTag out = new CompoundTag();
        out.putLong(POS_TAG, write.pos().asLong());
        out.put(STATE_TAG, NbtUtils.writeBlockState(write.state()));
        if (write.blockEntity() != null) {
            out.put(BLOCK_ENTITY_TAG, write.blockEntity().copy());
        }
        out.putLong(SEQUENCE_TAG, write.sequence());
        out.putLong(SOURCE_TAG, write.source());
        return out;
    }

    static Map<Long, List<DeferredWrite>> readSections(
            CompoundTag tag, String key, HolderGetter<Block> blocks) {
        Map<Long, List<DeferredWrite>> sections = new LinkedHashMap<>();
        ListTag list = tag.getList(key, Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag section = list.getCompound(index);
            List<DeferredWrite> writes = new ArrayList<>();
            ListTag entries = section.getList(WRITES_TAG, Tag.TAG_COMPOUND);
            for (int entry = 0; entry < entries.size(); entry++) {
                writes.add(readWrite(entries.getCompound(entry), blocks));
            }
            if (!writes.isEmpty()) {
                sections.put(section.getLong(SECTION_TAG), writes);
            }
        }
        return sections;
    }

    private static DeferredWrite readWrite(CompoundTag tag, HolderGetter<Block> blocks) {
        BlockState state = NbtUtils.readBlockState(blocks, tag.getCompound(STATE_TAG));
        CompoundTag blockEntity = tag.contains(BLOCK_ENTITY_TAG, Tag.TAG_COMPOUND)
                ? tag.getCompound(BLOCK_ENTITY_TAG)
                : null;
        return new DeferredWrite(
                BlockPos.of(tag.getLong(POS_TAG)),
                state,
                tag.getLong(SEQUENCE_TAG),
                blockEntity,
                tag.getLong(SOURCE_TAG));
    }
}
