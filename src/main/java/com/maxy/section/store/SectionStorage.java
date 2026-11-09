package com.maxy.section.store;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import com.maxy.section.SectionPosKey;
import com.mojang.logging.LogUtils;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

public final class SectionStorage {
    public static final String DIRECTORY_NAME = "maxy_sections";
    private static final String FILE_EXTENSION = ".nbt";
    private static final Logger LOGGER = LogUtils.getLogger();

    private final Path root;
    private final Path dimensionRoot;
    private final ResourceKey<Level> dimension;
    private final Registry<Biome> biomes;
    private final HolderLookup.Provider registries;
    private final Long2ObjectOpenHashMap<Path> chunkDirectories = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongOpenHashSet> knownSectionYs = new Long2ObjectOpenHashMap<>();

    public SectionStorage(
            Path worldRoot,
            ResourceKey<Level> dimension,
            Registry<Biome> biomes,
            HolderLookup.Provider registries) {
        this.root = storageRoot(Objects.requireNonNull(worldRoot, "worldRoot"));
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.biomes = Objects.requireNonNull(biomes, "biomes");
        this.registries = registries;
        this.dimensionRoot = this.resolveDimensionRoot();
    }

    public SectionStorage(Path worldRoot, ResourceKey<Level> dimension, Registry<Biome> biomes) {
        this(worldRoot, dimension, biomes, null);
    }

    public SectionStorage(Path worldRoot, ResourceKey<Level> dimension, RegistryAccess registries) {
        this(
                worldRoot,
                dimension,
                registries.registryOrThrow(Registries.BIOME),
                registries);
    }

    public static Path storageRoot(Path worldRoot) {
        return Objects.requireNonNull(worldRoot, "worldRoot").resolve(DIRECTORY_NAME);
    }

    public Path getRoot() {
        return this.root;
    }

    public Path getDimensionRoot() {
        return this.dimensionRoot;
    }

    public ResourceKey<Level> getDimension() {
        return this.dimension;
    }

    public Registry<Biome> getBiomes() {
        return this.biomes;
    }

    public Path fileFor(long sectionPos) {
        return this.chunkDirectory(sectionPos)
                .resolve(Integer.toString(SectionPosKey.y(sectionPos)) + FILE_EXTENSION);
    }

    public Optional<SectionData> load(long sectionPos) {
        if (!this.sectionYs(sectionPos).contains(SectionPosKey.y(sectionPos))) {
            return Optional.empty();
        }

        Path file = this.fileFor(sectionPos);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }

        try {
            CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            SectionData data = SectionSerializer.load(sectionPos, tag, this.biomes, this.registries);
            return Optional.of(data);
        } catch (Exception exception) {
            LOGGER.error("Failed to load MaxY section {} from {}", formatPos(sectionPos), file, exception);
            return Optional.empty();
        }
    }

    public boolean save(long sectionPos, SectionData data) {
        Objects.requireNonNull(data, "data");
        if (data.getPos() != sectionPos) {
            LOGGER.error(
                    "Refusing to save MaxY section data for {} into {}",
                    formatPos(data.getPos()),
                    formatPos(sectionPos));
            return false;
        }

        Path file = this.fileFor(sectionPos);
        Path temp = null;
        try {
            Path parent = file.getParent();
            Files.createDirectories(parent);
            CompoundTag tag = SectionSerializer.save(data, this.registries);
            temp = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
            NbtIo.writeCompressed(tag, temp);
            moveIntoPlace(temp, file);
            LongOpenHashSet sectionYs = this.knownSectionYs.get(SectionPosKey.chunkKey(sectionPos));
            if (sectionYs != null) {
                sectionYs.add(SectionPosKey.y(sectionPos));
            }
            return true;
        } catch (Exception exception) {
            LOGGER.error("Failed to save MaxY section {} to {}", formatPos(sectionPos), file, exception);
            deleteQuietly(temp);
            return false;
        }
    }

    public boolean delete(long sectionPos) {
        Path file = this.fileFor(sectionPos);
        try {
            Files.deleteIfExists(file);
            LongOpenHashSet sectionYs = this.knownSectionYs.get(SectionPosKey.chunkKey(sectionPos));
            if (sectionYs != null) {
                sectionYs.remove(SectionPosKey.y(sectionPos));
            }
            return true;
        } catch (IOException exception) {
            LOGGER.error("Failed to delete MaxY section {} at {}", formatPos(sectionPos), file, exception);
            return false;
        }
    }

    public boolean flush() {
        return true;
    }

    private Path chunkDirectory(long sectionPos) {
        long chunkKey = SectionPosKey.chunkKey(sectionPos);
        Path directory = this.chunkDirectories.get(chunkKey);
        if (directory != null) {
            return directory;
        }

        directory = this.dimensionRoot
                .resolve(Integer.toString(SectionPosKey.x(sectionPos)))
                .resolve(Integer.toString(SectionPosKey.z(sectionPos)));
        this.chunkDirectories.put(chunkKey, directory);
        return directory;
    }

    private LongOpenHashSet sectionYs(long sectionPos) {
        long chunkKey = SectionPosKey.chunkKey(sectionPos);
        LongOpenHashSet sectionYs = this.knownSectionYs.get(chunkKey);
        if (sectionYs != null) {
            return sectionYs;
        }

        sectionYs = new LongOpenHashSet();
        Path directory = this.chunkDirectory(sectionPos);
        if (Files.isDirectory(directory)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*" + FILE_EXTENSION)) {
                for (Path path : stream) {
                    if (!Files.isRegularFile(path)) {
                        continue;
                    }

                    String name = path.getFileName().toString();
                    if (!name.endsWith(FILE_EXTENSION)) {
                        continue;
                    }

                    try {
                        sectionYs.add(Integer.parseInt(
                                name.substring(0, name.length() - FILE_EXTENSION.length())));
                    } catch (NumberFormatException ignored) {
                    }
                }
            } catch (IOException exception) {
                LOGGER.debug("Failed to list MaxY section directory {}", directory, exception);
            }
        }

        this.knownSectionYs.put(chunkKey, sectionYs);
        return sectionYs;
    }

    private Path resolveDimensionRoot() {
        Path path = this.root.resolve(sanitizeSegment(this.dimension.location().getNamespace()));
        for (String segment : this.dimension.location().getPath().split("/")) {
            if (!segment.isEmpty()) {
                path = path.resolve(sanitizeSegment(segment));
            }
        }

        return path;
    }

    private static String sanitizeSegment(String segment) {
        if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            return "_";
        }

        StringBuilder result = new StringBuilder(segment.length());
        for (int index = 0; index < segment.length(); index++) {
            char character = segment.charAt(index);
            if ((character >= 'a' && character <= 'z')
                    || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9')
                    || character == '_'
                    || character == '-'
                    || character == '.') {
                result.append(character);
            } else {
                result.append('_');
            }
        }

        return result.toString();
    }

    private static void moveIntoPlace(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }

        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            LOGGER.warn("Failed to remove temporary MaxY section file {}", path, exception);
        }
    }

    private static String formatPos(long sectionPos) {
        return "(" + SectionPosKey.x(sectionPos)
                + ", " + SectionPosKey.y(sectionPos)
                + ", " + SectionPosKey.z(sectionPos) + ")";
    }
}
