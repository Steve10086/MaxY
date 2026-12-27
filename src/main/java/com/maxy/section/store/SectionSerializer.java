package com.maxy.section.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;

import com.maxy.section.SectionStatus;
import com.maxy.section.VanillaSectionAccess;
import com.mojang.logging.LogUtils;

import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class SectionSerializer {
    public static final int FORMAT_VERSION = 1;

    public static final String FORMAT_TAG = "maxy_format";
    public static final String POS_TAG = "pos";
    public static final String STATUS_TAG = "status";
    public static final String LAST_ACCESS_TICK_TAG = "last_access_tick";
    public static final String SECTION_TAG = "section";
    public static final String BLOCK_ENTITIES_TAG = "block_entities";
    public static final String ENTITIES_TAG = "entities";
    public static final String BLOCK_TICKS_TAG = "block_ticks";
    public static final String FLUID_TICKS_TAG = "fluid_ticks";
    public static final String BLOCK_LIGHT_TAG = "block_light";
    public static final String BLOCK_LIGHT_UNIFORM_TAG = "block_light_uniform";
    public static final String SKY_LIGHT_TAG = "sky_light";
    public static final String SKY_LIGHT_UNIFORM_TAG = "sky_light_uniform";
    public static final String SKY_SOURCE_DIGEST_TAG = "sky_source_digest";
    public static final String POST_PROCESSING_TAG = "post_processing";
    public static final String POST_PROCESSING_SIZE_TAG = "post_processing_size";
    public static final String ATTACHMENTS_TAG = "attachments";

    private static final String BLOCK_ENTITY_X_TAG = "x";
    private static final String BLOCK_ENTITY_Y_TAG = "y";
    private static final String BLOCK_ENTITY_Z_TAG = "z";
    private static final String ENTITY_UUID_TAG = "UUID";
    private static final int POST_PROCESSING_PER_LONG = 4;
    private static final Logger LOGGER = LogUtils.getLogger();

    private SectionSerializer() {
    }

    public static CompoundTag save(SectionData data, HolderLookup.Provider registries) {
        Objects.requireNonNull(data, "data");
        CompoundTag tag = new CompoundTag();
        tag.putInt(FORMAT_TAG, FORMAT_VERSION);
        tag.putLong(POS_TAG, data.getPos());
        tag.putString(STATUS_TAG, data.getStatus().getName());
        tag.putLong(LAST_ACCESS_TICK_TAG, data.getLastAccessTick());

        LevelChunkSection section = sectionOf(data);
        if (section != null) {
            tag.putByteArray(SECTION_TAG, encodeSection(section));
        }

        if (data.hasBlockEntities()) {
            tag.put(BLOCK_ENTITIES_TAG, saveBlockEntities(data));
        }

        if (data.hasEntities()) {
            tag.put(ENTITIES_TAG, saveEntities(data));
        }

        if (data.hasBlockTicks()) {
            tag.put(BLOCK_TICKS_TAG, saveTicks(data.getBlockTicks()));
        }

        if (data.hasFluidTicks()) {
            tag.put(FLUID_TICKS_TAG, saveTicks(data.getFluidTicks()));
        }

        if (data.hasBlockLight()) {
            byte[] blockLight = data.getBlockLight();
            int uniform = uniformLightByte(blockLight);
            if (uniform >= 0) {
                tag.putByte(BLOCK_LIGHT_UNIFORM_TAG, (byte) uniform);
            } else {
                tag.putByteArray(BLOCK_LIGHT_TAG, blockLight);
            }
        }

        if (data.hasSkyLight()) {
            byte[] skyLight = data.getSkyLight();
            int uniform = uniformLightByte(skyLight);
            if (uniform >= 0) {
                tag.putByte(SKY_LIGHT_UNIFORM_TAG, (byte) uniform);
            } else {
                tag.putByteArray(SKY_LIGHT_TAG, skyLight);
            }
            if (data.hasSkySourceDigest()) {
                tag.putLong(SKY_SOURCE_DIGEST_TAG, data.getSkySourceDigest());
            }
        }

        if (data.hasPostProcessing()) {
            List<Short> positions = data.getPostProcessing();
            tag.putLongArray(POST_PROCESSING_TAG, packPostProcessing(positions));
            tag.putInt(POST_PROCESSING_SIZE_TAG, positions.size());
        }

        if (data.hasAttachments()) {
            tag.put(ATTACHMENTS_TAG, data.getAttachments().copy());
        }

        return tag;
    }

    public static SectionData load(
            long sectionPos,
            CompoundTag tag,
            Registry<Biome> biomes,
            HolderLookup.Provider registries) {
        Objects.requireNonNull(tag, "tag");
        Objects.requireNonNull(biomes, "biomes");

        int format = tag.contains(FORMAT_TAG, Tag.TAG_INT) ? tag.getInt(FORMAT_TAG) : 0;
        if (format > FORMAT_VERSION) {
            LOGGER.warn("Loading MaxY section with newer format {} (supported {})", format, FORMAT_VERSION);
        }

        if (tag.contains(POS_TAG, Tag.TAG_LONG) && tag.getLong(POS_TAG) != sectionPos) {
            LOGGER.warn(
                    "MaxY section file position {} does not match requested {}",
                    tag.getLong(POS_TAG),
                    sectionPos);
        }

        SectionStatus status = SectionStatus.byName(tag.getString(STATUS_TAG));
        if (status == null) {
            status = SectionStatus.FULL;
        }

        SectionData data = new SectionData(sectionPos, status);
        data.setLastAccessTick(tag.getLong(LAST_ACCESS_TICK_TAG));

        if (tag.contains(SECTION_TAG, Tag.TAG_BYTE_ARRAY)) {
            byte[] encoded = tag.getByteArray(SECTION_TAG);
            if (encoded.length > 0) {
                data.setSection(decodeSection(encoded, biomes));
            }
        }

        ListTag blockEntities = tag.getList(BLOCK_ENTITIES_TAG, Tag.TAG_COMPOUND);
        for (int index = 0; index < blockEntities.size(); index++) {
            CompoundTag entry = blockEntities.getCompound(index);
            BlockPos pos = new BlockPos(
                    entry.getInt(BLOCK_ENTITY_X_TAG),
                    entry.getInt(BLOCK_ENTITY_Y_TAG),
                    entry.getInt(BLOCK_ENTITY_Z_TAG));
            data.putBlockEntity(pos, entry);
        }

        ListTag entities = tag.getList(ENTITIES_TAG, Tag.TAG_COMPOUND);
        for (int index = 0; index < entities.size(); index++) {
            CompoundTag entry = entities.getCompound(index);
            if (!entry.hasUUID(ENTITY_UUID_TAG)) {
                LOGGER.warn("Skipping MaxY section entity without UUID at section {}", sectionPos);
                continue;
            }

            data.putEntity(entry.getUUID(ENTITY_UUID_TAG), entry);
        }

        loadTicks(tag.getList(BLOCK_TICKS_TAG, Tag.TAG_COMPOUND), data.getBlockTicks());
        loadTicks(tag.getList(FLUID_TICKS_TAG, Tag.TAG_COMPOUND), data.getFluidTicks());

        byte[] blockLight = null;
        if (tag.contains(BLOCK_LIGHT_UNIFORM_TAG, Tag.TAG_BYTE)) {
            byte fill = tag.getByte(BLOCK_LIGHT_UNIFORM_TAG);
            blockLight = new byte[DataLayer.SIZE];
            if (fill != 0) {
                java.util.Arrays.fill(blockLight, fill);
            }
        } else {
            blockLight = loadLight(tag, BLOCK_LIGHT_TAG, sectionPos);
        }
        if (blockLight != null) {
            data.setBlockLight(blockLight);
        }

        byte[] skyLight = null;
        if (tag.contains(SKY_LIGHT_UNIFORM_TAG, Tag.TAG_BYTE)) {
            byte fill = tag.getByte(SKY_LIGHT_UNIFORM_TAG);
            skyLight = new byte[DataLayer.SIZE];
            if (fill != 0) {
                java.util.Arrays.fill(skyLight, fill);
            }
        } else {
            skyLight = loadLight(tag, SKY_LIGHT_TAG, sectionPos);
        }
        if (skyLight != null) {
            if (tag.contains(SKY_SOURCE_DIGEST_TAG, Tag.TAG_LONG)) {
                data.setSkyLight(skyLight, tag.getLong(SKY_SOURCE_DIGEST_TAG));
            } else {
                data.setSkyLight(skyLight);
            }
        }

        if (tag.contains(POST_PROCESSING_TAG, Tag.TAG_LONG_ARRAY)) {
            List<Short> positions = unpackPostProcessing(
                    tag.getLongArray(POST_PROCESSING_TAG),
                    tag.getInt(POST_PROCESSING_SIZE_TAG));
            data.setPostProcessing(positions);
        }

        if (tag.contains(ATTACHMENTS_TAG, Tag.TAG_COMPOUND)) {
            data.setAttachments(tag.getCompound(ATTACHMENTS_TAG).copy());
        }

        data.clearDirty();
        return data;
    }

    /**
     * Decodes only the {@link LevelChunkSection} payload when {@code tag} represents a {@link SectionStatus#FULL}
     * section with block data, skipping block entities, entities, ticks, light layers, post-processing, and attachments.
     * Returns {@code null} for non-FULL or sectionless tags.
     */
    @javax.annotation.Nullable
    public static LevelChunkSection loadFullSectionOnly(CompoundTag tag, Registry<Biome> biomes) {
        SectionStatus status = SectionStatus.byName(tag.getString(STATUS_TAG));
        if (status != null && status != SectionStatus.FULL) {
            return null;
        }
        if (!tag.contains(SECTION_TAG, Tag.TAG_BYTE_ARRAY)) {
            return null;
        }
        byte[] encoded = tag.getByteArray(SECTION_TAG);
        if (encoded.length == 0) {
            return null;
        }
        return decodeSection(encoded, biomes);
    }

    public static byte[] encodeSection(LevelChunkSection section) {
        Objects.requireNonNull(section, "section");
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        section.write(buffer);
        byte[] data = new byte[buffer.readableBytes()];
        buffer.readBytes(data);
        return data;
    }

    public static LevelChunkSection decodeSection(byte[] data, Registry<Biome> biomes) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(biomes, "biomes");
        LevelChunkSection section = new LevelChunkSection(biomes);
        if (data.length > 0) {
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
            section.read(buffer);
        }

        return section;
    }

    private static int uniformLightByte(byte[] data) {
        if (data == null || data.length != DataLayer.SIZE) {
            return -1;
        }
        byte first = data[0];
        if (first != 0 && first != (byte) 0xFF) {
            return -1;
        }
        for (int i = 1; i < data.length; i++) {
            if (data[i] != first) {
                return -1;
            }
        }
        return first & 0xFF;
    }

    private static LevelChunkSection sectionOf(SectionData data) {
        // A materialized section is the live one; the stored payload can be a stale copy left
        // from an earlier dematerialization (edits after generation, such as the End podium, were
        // saved from it and lost). Same order as SectionRuntime.storedSection.
        if (data.getAccess() instanceof VanillaSectionAccess vanillaAccess) {
            return vanillaAccess.getSection();
        }

        return data.getSection();
    }

    private static ListTag saveBlockEntities(SectionData data) {
        ListTag list = new ListTag();
        for (Map.Entry<BlockPos, CompoundTag> entry : data.getBlockEntities().entrySet()) {
            BlockPos pos = entry.getKey();
            CompoundTag blockEntity = entry.getValue().copy();
            blockEntity.putInt(BLOCK_ENTITY_X_TAG, pos.getX());
            blockEntity.putInt(BLOCK_ENTITY_Y_TAG, pos.getY());
            blockEntity.putInt(BLOCK_ENTITY_Z_TAG, pos.getZ());
            list.add(blockEntity);
        }

        return list;
    }

    private static ListTag saveEntities(SectionData data) {
        ListTag list = new ListTag();
        for (Map.Entry<UUID, CompoundTag> entry : data.getEntities().entrySet()) {
            UUID uuid = entry.getKey();
            CompoundTag entity = entry.getValue().copy();
            entity.putUUID(ENTITY_UUID_TAG, uuid);
            list.add(entity);
        }

        return list;
    }

    private static ListTag saveTicks(java.util.List<CompoundTag> ticks) {
        ListTag list = new ListTag();
        for (CompoundTag tick : ticks) {
            list.add(tick.copy());
        }

        return list;
    }

    private static void loadTicks(ListTag source, java.util.List<CompoundTag> target) {
        for (int index = 0; index < source.size(); index++) {
            target.add(source.getCompound(index));
        }
    }

    private static byte[] loadLight(CompoundTag tag, String key, long sectionPos) {
        if (!tag.contains(key, Tag.TAG_BYTE_ARRAY)) {
            return null;
        }

        byte[] data = tag.getByteArray(key);
        if (data.length != DataLayer.SIZE) {
            LOGGER.warn(
                    "Ignoring MaxY section light {} with {} bytes at section {} (expected {})",
                    key,
                    data.length,
                    sectionPos,
                    DataLayer.SIZE);
            return null;
        }

        return data;
    }

    private static long[] packPostProcessing(List<Short> positions) {
        int longCount = (positions.size() + POST_PROCESSING_PER_LONG - 1) / POST_PROCESSING_PER_LONG;
        long[] packed = new long[longCount];
        for (int index = 0; index < positions.size(); index++) {
            int shift = (index % POST_PROCESSING_PER_LONG) * Short.SIZE;
            packed[index / POST_PROCESSING_PER_LONG] |= ((long) positions.get(index) & 0xFFFFL) << shift;
        }

        return packed;
    }

    private static List<Short> unpackPostProcessing(long[] packed, int size) {
        int available = packed.length * POST_PROCESSING_PER_LONG;
        int count = Math.max(0, Math.min(size, available));
        List<Short> positions = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int shift = (index % POST_PROCESSING_PER_LONG) * Short.SIZE;
            positions.add((short) ((packed[index / POST_PROCESSING_PER_LONG] >>> shift) & 0xFFFFL));
        }

        return positions;
    }
}
