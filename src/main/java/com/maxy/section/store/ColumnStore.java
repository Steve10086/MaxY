package com.maxy.section.store;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.attachment.IAttachmentHolder;

/**
 * Read-only compatibility view over the column metadata that vanilla still stores in a
 * {@link LevelChunk}: heightmaps, structure starts/references, biomes and data attachments.
 *
 * <p>This class never migrates or replaces vanilla storage. It exists so the rest of MaxY can
 * depend on one column-level API while {@code SectionRuntime} keeps using vanilla {@code LevelChunk}
 * as its backing store until the section store takes over persistence.</p>
 */
public final class ColumnStore {
    private final LevelChunk chunk;

    public ColumnStore(LevelChunk chunk) {
        this.chunk = Objects.requireNonNull(chunk, "chunk");
    }

    public LevelChunk getChunk() {
        return this.chunk;
    }

    public long chunkKey() {
        return this.chunk.getPos().toLong();
    }

    public int getMinSection() {
        return this.chunk.getMinSection();
    }

    public int getMaxSection() {
        return this.chunk.getMaxSection();
    }

    public int getSectionsCount() {
        return this.chunk.getSectionsCount();
    }

    public Collection<Map.Entry<Heightmap.Types, Heightmap>> getHeightmaps() {
        return this.chunk.getHeightmaps();
    }

    @Nullable
    public Heightmap getHeightmap(Heightmap.Types type) {
        Objects.requireNonNull(type, "type");
        for (Map.Entry<Heightmap.Types, Heightmap> entry : this.chunk.getHeightmaps()) {
            if (entry.getKey() == type) {
                return entry.getValue();
            }
        }

        return null;
    }

    public int getHeight(Heightmap.Types type, int x, int z) {
        return this.chunk.getHeight(type, x, z);
    }

    public Map<Structure, StructureStart> getStructureStarts() {
        return this.chunk.getAllStarts();
    }

    public Map<Structure, LongSet> getStructureReferences() {
        return this.chunk.getAllReferences();
    }

    @Nullable
    public LevelChunkSection getSection(int sectionY) {
        if (sectionY < this.getMinSection() || sectionY >= this.getMaxSection()) {
            return null;
        }

        int index = this.chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= this.chunk.getSectionsCount()) {
            return null;
        }

        return this.chunk.getSection(index);
    }

    @Nullable
    public PalettedContainerRO<Holder<Biome>> getBiomes(int sectionY) {
        LevelChunkSection section = this.getSection(sectionY);
        return section == null ? null : section.getBiomes();
    }

    @Nullable
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        return this.chunk.getNoiseBiome(quartX, quartY, quartZ);
    }

    @Nullable
    public Holder<Biome> getBiomeAt(int blockX, int blockY, int blockZ) {
        return this.getNoiseBiome(
                QuartPos.fromBlock(blockX),
                QuartPos.fromBlock(blockY),
                QuartPos.fromBlock(blockZ));
    }

    public long sectionKey(int sectionY) {
        return SectionPos.asLong(this.chunk.getPos().x, sectionY, this.chunk.getPos().z);
    }

    public boolean hasAttachments() {
        return this.chunk.hasAttachments();
    }

    public boolean hasAttachment(AttachmentType<?> type) {
        return this.chunk.hasData(type);
    }

    @Nullable
    public <T> T getAttachment(AttachmentType<T> type) {
        return this.chunk.getExistingDataOrNull(type);
    }

    public AttachmentHolder.AsField getAttachmentHolder() {
        return this.chunk.getAttachmentHolder();
    }

    public IAttachmentHolder asAttachmentHolder() {
        return this.chunk;
    }
}
