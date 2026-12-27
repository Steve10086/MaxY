package com.maxy.section.generation;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Persistence for the column-scoped 2D metadata created by the column lifecycle.
 *
 * <p>Written once when the column enters generation and read back when the column is loaded, in
 * vanilla region files ({@code maxy_columns/<dimension>/r.<x>.<z>.mca}, 32x32 columns per file;
 * see {@link com.maxy.section.store.MaxYRegionFiles}). It is deliberately separate from
 * {@code maxy_sections}; section files never own column metadata and section stages never write
 * here.</p>
 */
public final class ColumnMetadataStorage implements AutoCloseable {
    public static final String DIRECTORY_NAME = "maxy_columns";
    private static final String FORMAT_TAG = "maxy_column_format";
    private static final String COLUMN_KEY_TAG = "column_key";
    private static final String MIN_SECTION_TAG = "min_section";
    private static final String MAX_SECTION_TAG = "max_section";
    private static final String HEIGHTMAPS_TAG = "heightmaps";
    private static final String BIOMES_TAG = "surface_biomes";
    private static final String NOISE_PROFILE_TAG = "noise_profile";
    private static final String BAND_HEIGHTMAPS_TAG = "band_heightmaps";
    private static final String NOISE_PROFILE_MIN_Y_TAG = "min_y";
    private static final String NOISE_PROFILE_MAX_Y_TAG = "max_y";
    private static final String NOISE_PROFILE_OFFSETS_TAG = "offsets";
    private static final String NOISE_PROFILE_TOPS_TAG = "tops";
    private static final String NOISE_PROFILE_CATEGORIES_TAG = "categories";
    /** Version 2 adds the optional raw NOISE-stage profile used by section SURFACE. */
    private static final int FORMAT_VERSION = 2;
    private static final Logger LOGGER = LogUtils.getLogger();

    private final Path root;
    private final Path dimensionRoot;
    private final Registry<Biome> biomes;
    private final com.maxy.section.store.MaxYRegionFiles regionFiles;
    private final Set<String> knownRegions;

    public ColumnMetadataStorage(Path worldRoot, ResourceKey<Level> dimension, Registry<Biome> biomes) {
        Objects.requireNonNull(worldRoot, "worldRoot");
        Objects.requireNonNull(dimension, "dimension");
        this.biomes = Objects.requireNonNull(biomes, "biomes");
        this.root = worldRoot.resolve(DIRECTORY_NAME);
        this.dimensionRoot = com.maxy.section.store.SectionStorage.dimensionRoot(this.root, dimension);
        this.regionFiles = new com.maxy.section.store.MaxYRegionFiles(
                new net.minecraft.world.level.chunk.storage.RegionStorageInfo(
                        String.valueOf(worldRoot.getFileName()), dimension, DIRECTORY_NAME),
                this.dimensionRoot);
        this.knownRegions = scanRegions(this.dimensionRoot);
    }

    private static Set<String> scanRegions(Path dir) {
        Set<String> regions = ConcurrentHashMap.newKeySet();
        if (!Files.isDirectory(dir)) {
            return regions;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "r.*.*.mca")) {
            for (Path file : files) {
                regions.add(file.getFileName().toString());
            }
        } catch (IOException ignored) {
        }
        return regions;
    }

    private static String regionKey(long columnKey) {
        return "r." + (ChunkPos.getX(columnKey) >> 5) + "." + (ChunkPos.getZ(columnKey) >> 5) + ".mca";
    }

    public boolean mayExistOnDisk(long columnKey) {
        return !this.knownRegions.isEmpty() && this.knownRegions.contains(regionKey(columnKey));
    }

    public Path getDimensionRoot() {
        return this.dimensionRoot;
    }

    public Optional<ColumnMetadata> load(long columnKey) {
        if (!this.mayExistOnDisk(columnKey)) {
            return Optional.empty();
        }
        String file = "column " + ChunkPos.getX(columnKey) + "," + ChunkPos.getZ(columnKey);
        try {
            CompoundTag tag = this.regionFiles.read("", ChunkPos.getX(columnKey), ChunkPos.getZ(columnKey));
            if (tag == null) {
                return Optional.empty();
            }
            if (tag.getInt(FORMAT_TAG) > FORMAT_VERSION) {
                LOGGER.warn("Loading MaxY column metadata with newer format {}", tag.getInt(FORMAT_TAG));
            }
            long storedKey = tag.getLong(COLUMN_KEY_TAG);
            if (storedKey != columnKey) {
                LOGGER.warn(
                        "MaxY column metadata file {} contains column {}, expected {}",
                        file,
                        storedKey,
                        columnKey);
            }

            int[] primary = null;
            CompoundTag heightmaps = tag.getCompound(HEIGHTMAPS_TAG);
            Map<Heightmap.Types, int[]> heights = new EnumMap<>(Heightmap.Types.class);
            for (Heightmap.Types type : Heightmap.Types.values()) {
                if (!heightmaps.contains(type.name(), Tag.TAG_INT_ARRAY)) {
                    throw new IOException("Column metadata is missing heightmap " + type);
                }
                int[] values = heightmaps.getIntArray(type.name());
                if (values.length != ColumnMetadata.SURFACE_VALUE_COUNT) {
                    throw new IOException("Column metadata heightmap " + type + " has wrong size");
                }
                heights.put(type, values);
                if (type == Heightmap.Types.WORLD_SURFACE_WG) {
                    primary = values;
                }
            }
            if (primary == null) {
                throw new IOException("Column metadata is missing WORLD_SURFACE_WG");
            }

            ListTag biomeList = tag.getList(BIOMES_TAG, Tag.TAG_STRING);
            if (biomeList.size() != ColumnMetadata.SURFACE_VALUE_COUNT) {
                throw new IOException("Column metadata has wrong biome count " + biomeList.size());
            }
            @SuppressWarnings("unchecked")
            Holder<Biome>[] biomes = new Holder[ColumnMetadata.SURFACE_VALUE_COUNT];
            for (int index = 0; index < biomes.length; index++) {
                ResourceLocation id = ResourceLocation.tryParse(biomeList.getString(index));
                if (id == null) {
                    throw new IOException("Invalid biome id in column metadata: " + biomeList.getString(index));
                }
                Optional<Holder.Reference<Biome>> holder =
                        this.biomes.getHolder(ResourceKey.create(Registries.BIOME, id));
                if (holder.isEmpty()) {
                    throw new IOException("Unknown biome id in column metadata: " + id);
                }
                biomes[index] = holder.get();
            }

            ColumnNoiseProfile noiseProfile = null;
            if (tag.contains(NOISE_PROFILE_TAG, Tag.TAG_COMPOUND)) {
                CompoundTag profileTag = tag.getCompound(NOISE_PROFILE_TAG);
                try {
                    noiseProfile = new ColumnNoiseProfile(
                            profileTag.getInt(NOISE_PROFILE_MIN_Y_TAG),
                            profileTag.contains(NOISE_PROFILE_MAX_Y_TAG, Tag.TAG_INT)
                                    ? profileTag.getInt(NOISE_PROFILE_MAX_Y_TAG)
                                    : Integer.MAX_VALUE,
                            profileTag.getIntArray(NOISE_PROFILE_OFFSETS_TAG),
                            profileTag.getIntArray(NOISE_PROFILE_TOPS_TAG),
                            profileTag.getByteArray(NOISE_PROFILE_CATEGORIES_TAG));
                } catch (IllegalArgumentException exception) {
                    // A damaged profile is dropped, not fatal: the column lifecycle regenerates
                    // metadata whose profile is missing (SectionRuntime.initializeColumnMetadata).
                    LOGGER.warn("Ignoring invalid MaxY noise profile in {}: {}", file, exception.getMessage());
                }
            }

            Map<Integer, Map<Heightmap.Types, int[]>> bandHeights = new java.util.HashMap<>();
            CompoundTag bands = tag.getCompound(BAND_HEIGHTMAPS_TAG);
            for (String top : bands.getAllKeys()) {
                CompoundTag bandTag = bands.getCompound(top);
                Map<Heightmap.Types, int[]> band = new EnumMap<>(Heightmap.Types.class);
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    int[] values = bandTag.getIntArray(type.name());
                    if (values.length != ColumnMetadata.SURFACE_VALUE_COUNT) {
                        throw new IOException("Column metadata band heightmap " + top + " " + type + " has wrong size");
                    }
                    band.put(type, values);
                }
                bandHeights.put(Integer.parseInt(top), band);
            }

            return Optional.of(new ColumnMetadata(
                    columnKey,
                    tag.getInt(MIN_SECTION_TAG),
                    tag.getInt(MAX_SECTION_TAG),
                    heights,
                    biomes,
                    noiseProfile,
                    null,
                    bandHeights));
        } catch (Exception exception) {
            LOGGER.error("Failed to load MaxY column metadata {} from {}", columnKey, file, exception);
            return Optional.empty();
        }
    }

    public boolean save(ColumnMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        String file = "column " + ChunkPos.getX(metadata.columnKey()) + "," + ChunkPos.getZ(metadata.columnKey());
        try {
            CompoundTag tag = new CompoundTag();
            tag.putInt(FORMAT_TAG, FORMAT_VERSION);
            tag.putLong(COLUMN_KEY_TAG, metadata.columnKey());
            tag.putInt(MIN_SECTION_TAG, metadata.minSection());
            tag.putInt(MAX_SECTION_TAG, metadata.maxSection());

            CompoundTag heightmaps = new CompoundTag();
            for (Heightmap.Types type : Heightmap.Types.values()) {
                int[] values = new int[ColumnMetadata.SURFACE_VALUE_COUNT];
                for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z++) {
                    for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x++) {
                        values[z * ColumnMetadata.COLUMN_WIDTH + x] = metadata.height(type, x, z);
                    }
                }
                heightmaps.putIntArray(type.name(), values);
            }
            tag.put(HEIGHTMAPS_TAG, heightmaps);
            if (!metadata.bandHeights().isEmpty()) {
                CompoundTag bands = new CompoundTag();
                metadata.bandHeights().forEach((top, band) -> {
                    CompoundTag bandTag = new CompoundTag();
                    band.forEach((type, values) -> bandTag.putIntArray(type.name(), values));
                    bands.put(Integer.toString(top), bandTag);
                });
                tag.put(BAND_HEIGHTMAPS_TAG, bands);
            }

            ListTag biomeList = new ListTag();
            for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z++) {
                for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x++) {
                    Holder<Biome> biome = metadata.surfaceBiome(x, z);
                    if (biome == null) {
                        throw new IOException("Column metadata has a null surface biome");
                    }
                    ResourceLocation id = this.biomes.getKey(biome.value());
                    if (id == null) {
                        throw new IOException("Biome is not registered: " + biome);
                    }
                    biomeList.add(StringTag.valueOf(id.toString()));
                }
            }
            tag.put(BIOMES_TAG, biomeList);

            ColumnNoiseProfile noiseProfile = metadata.noiseProfile();
            if (noiseProfile != null) {
                CompoundTag profileTag = new CompoundTag();
                profileTag.putInt(NOISE_PROFILE_MIN_Y_TAG, noiseProfile.minY());
                profileTag.putInt(NOISE_PROFILE_MAX_Y_TAG, noiseProfile.maxY());
                profileTag.putIntArray(NOISE_PROFILE_OFFSETS_TAG, noiseProfile.offsetsView());
                profileTag.putIntArray(NOISE_PROFILE_TOPS_TAG, noiseProfile.topsView());
                profileTag.putByteArray(NOISE_PROFILE_CATEGORIES_TAG, noiseProfile.categoriesView());
                tag.put(NOISE_PROFILE_TAG, profileTag);
            }

            this.knownRegions.add(regionKey(metadata.columnKey()));
            this.regionFiles.write(
                    "", ChunkPos.getX(metadata.columnKey()), ChunkPos.getZ(metadata.columnKey()), tag);
            return true;
        } catch (Exception exception) {
            LOGGER.error("Failed to save MaxY column metadata {} to {}", metadata.columnKey(), file, exception);
            return false;
        }
    }

    public void flush() {
        try {
            this.regionFiles.flush();
        } catch (IOException exception) {
            LOGGER.error("Failed to flush MaxY column metadata region files", exception);
        }
    }

    @Override
    public void close() {
        try {
            this.regionFiles.close();
        } catch (IOException exception) {
            LOGGER.error("Failed to close MaxY column metadata region files", exception);
        }
    }
}
