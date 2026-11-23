package com.maxy.client;

import com.maxy.section.SectionFaces;

import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * A client section's faces ({@link SectionFaces#scan}: open faces, and faces with blocks on them),
 * cached on the section itself (LevelChunkSectionFaceCacheMixin, which drops the cache when the
 * section's blocks change). The fog asks for the faces of many sections every few ticks, and
 * computing them reads every block on each face.
 */
public interface SectionFaceCache {
    /** The cached faces, or -1 when they are not computed since the section last changed. */
    int maxy$faces();

    void maxy$setFaces(int faces);

    /** The open faces of the section (see {@link SectionFaces#of}). */
    static int openFaces(LevelChunkSection section) {
        return faces(section) & 63;
    }

    /** The faces of the section with any non-air block on them. */
    static int blockFaces(LevelChunkSection section) {
        return faces(section) >> 6;
    }

    private static int faces(LevelChunkSection section) {
        if (!(section instanceof SectionFaceCache cache)) {
            return SectionFaces.scan(section);
        }
        int faces = cache.maxy$faces();
        if (faces < 0) {
            faces = SectionFaces.scan(section);
            cache.maxy$setFaces(faces);
        }
        return faces;
    }
}
