package com.maxy.api;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

/** Entry point of MaxY's generator API. */
public final class MaxYApi {
    /**
     * Largest range (blocks) MaxY evaluates per column for column-level values: the whole noise
     * range (after clamping to the level) without a {@link ColumnNoiseWindow}, else the window. A
     * managed dimension above it crashes the server when a player enters it or generation is
     * requested there, before anything is generated.
     */
    public static final int MAX_FULL_EVALUATION_NOISE_HEIGHT = 2048;

    private static final Map<ResourceKey<NoiseGeneratorSettings>, ColumnNoiseWindow> COLUMN_WINDOWS =
            new ConcurrentHashMap<>();

    private static final Map<ResourceKey<NoiseGeneratorSettings>, FarSections> FAR_SECTIONS =
            new ConcurrentHashMap<>();

    private MaxYApi() {
    }

    /**
     * Registers {@code sections} for every noise generator using {@code settings}; register during
     * mod construction or common setup. Null removes it. Returns the one it replaces, if any.
     */
    @Nullable
    public static FarSections registerFarSections(
            ResourceKey<NoiseGeneratorSettings> settings, @Nullable FarSections sections) {
        Objects.requireNonNull(settings, "settings");
        return sections == null ? FAR_SECTIONS.remove(settings) : FAR_SECTIONS.put(settings, sections);
    }

    /** The far sections for {@code generator}'s registered noise settings, or null. */
    @Nullable
    public static FarSections farSections(NoiseBasedChunkGenerator generator) {
        return generator.generatorSettings().unwrapKey().map(FAR_SECTIONS::get).orElse(null);
    }

    /**
     * Registers {@code window} for every noise generator using {@code settings}; register during
     * mod construction or common setup. Null removes it. Returns the window it replaces, if any.
     */
    @Nullable
    public static ColumnNoiseWindow registerColumnNoiseWindow(
            ResourceKey<NoiseGeneratorSettings> settings, @Nullable ColumnNoiseWindow window) {
        Objects.requireNonNull(settings, "settings");
        return window == null ? COLUMN_WINDOWS.remove(settings) : COLUMN_WINDOWS.put(settings, window);
    }

    /** The window for {@code generator}'s registered noise settings; inline settings have none. */
    @Nullable
    public static ColumnNoiseWindow columnNoiseWindow(NoiseBasedChunkGenerator generator) {
        return generator.generatorSettings().unwrapKey().map(COLUMN_WINDOWS::get).orElse(null);
    }
}
