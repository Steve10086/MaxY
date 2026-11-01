package com.maxy.section;

import java.util.List;

/**
 * Generation status of a 16x16x16 section.
 *
 * <p>The order and indices mirror {@code net.minecraft.world.level.chunk.status.ChunkStatus}
 * exactly, so section generation can map one-to-one onto the vanilla stage sequence.</p>
 *
 * <p>This enum is <strong>not</strong> a registry object. It is deliberately not registered in
 * {@code BuiltInRegistries.CHUNK_STATUS}; section status is internal MaxY state, not a datapack
 * registry entry.</p>
 */
public enum SectionStatus {
    EMPTY(0, "empty"),
    STRUCTURE_STARTS(1, "structure_starts"),
    STRUCTURE_REFERENCES(2, "structure_references"),
    BIOMES(3, "biomes"),
    NOISE(4, "noise"),
    SURFACE(5, "surface"),
    CARVERS(6, "carvers"),
    FEATURES(7, "features"),
    INITIALIZE_LIGHT(8, "initialize_light"),
    LIGHT(9, "light"),
    SPAWN(10, "spawn"),
    FULL(11, "full");

    private static final List<SectionStatus> STATUS_LIST = List.of(values());

    private final int index;
    private final String name;

    SectionStatus(int index, String name) {
        this.index = index;
        this.name = name;
    }

    public int getIndex() {
        return this.index;
    }

    public SectionStatus getParent() {
        return this.index == 0 ? this : STATUS_LIST.get(this.index - 1);
    }

    /**
     * The bare stage name, matching the path of the corresponding {@code ChunkStatus} id
     * (for example {@code "structure_starts"}). It has no namespace because this enum is not
     * backed by a registry.
     */
    public String getName() {
        return this.name;
    }

    /**
     * Resolves a stage by name. Both bare names ({@code "structure_starts"}) and namespaced
     * names ({@code "minecraft:structure_starts"}) are accepted.
     *
     * @return the matching status, or {@code null} if the name is unknown
     */
    public static SectionStatus byName(String name) {
        if (name == null) {
            return null;
        }

        String path = name;
        int colon = path.indexOf(':');
        if (colon >= 0) {
            path = path.substring(colon + 1);
        }

        for (SectionStatus status : STATUS_LIST) {
            if (status.name.equals(path)) {
                return status;
            }
        }

        return null;
    }

    /**
     * All statuses in ascending index order. The returned list is immutable.
     */
    public static List<SectionStatus> getStatusList() {
        return STATUS_LIST;
    }

    public boolean isOrAfter(SectionStatus status) {
        return this.index >= status.index;
    }

    public boolean isBefore(SectionStatus status) {
        return this.index < status.index;
    }

    public boolean isAfter(SectionStatus status) {
        return this.index > status.index;
    }

    public boolean isOrBefore(SectionStatus status) {
        return this.index <= status.index;
    }

    @Override
    public String toString() {
        return this.name;
    }
}
