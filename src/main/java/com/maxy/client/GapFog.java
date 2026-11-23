package com.maxy.client;

import java.nio.ByteBuffer;
import java.util.Arrays;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/**
 * The gap fog: fog at each gap the camera can see (FrontierFog.visibleGaps), inside the outer fog's
 * shape (outside it the outer fog covers them) and next to arrived blocks ({@link GapField#nextToTerrain}).
 * It is no geometry of its own: the terrain fog applies
 * it (FogControl.BOX_GLSL), in the world's three dimensions, from a field of per-section distances to
 * the gaps ({@link GapField}) uploaded as a 3D texture on texture unit {@link #UNIT}.
 *
 * <ul>
 *   <li>A gap with arrived terrain behind it holds a fog body: opaque where the section is missing,
 *       thinning over a transition whose width flows through the world (median 1.5 sections). Each
 *       vertex takes the fog the line of sight from the camera crosses, so blocks behind the body
 *       are hidden and blocks around it come out of the fog with their distance from it.</li>
 *   <li>A gap with only unloaded sections behind it holds no body: the blocks around it fade into
 *       fog with their nearness to it, fully at its edge.</li>
 * </ul>
 *
 * <p>Gaps missing for {@link #DELAY_MS} fade in over {@link #FADE_MS} (a fading gap counts as
 * farther). Not under shader packs (FrontierFog.active).</p>
 */
public final class GapFog {
    /** Texture unit of the field: past the units vanilla's state tracking knows. */
    public static final int UNIT = 15;
    private static final long DELAY_MS = 150L;
    private static final long FADE_MS = 400L;
    private static final int UPDATE_TICKS = 4;

    private static Long2LongOpenHashMap missingSince = new Long2LongOpenHashMap();
    /** Whether the line of sight through a gap meets arrived terrain; cleared when the camera changes section. */
    private static final Long2BooleanOpenHashMap TERRAIN_BEHIND = new Long2BooleanOpenHashMap();
    private static long cameraSection = Long.MIN_VALUE;
    private static long lastUpdate = Long.MIN_VALUE / 2;
    private static final long START = System.nanoTime();

    /** The gaps in the field and their kind (bit 8: terrain behind) and fade (0..255): the field is rebuilt when they change. */
    private static long[] fieldGaps = new long[0];
    private static int[] fieldKinds = new int[0];
    private static int texture;
    private static boolean hasField;
    /** The field's lowest corner (block coordinates) and size in sections. */
    private static int minX;
    private static int minY;
    private static int minZ;
    private static int sizeX;
    private static int sizeY;
    private static int sizeZ;

    private GapFog() {
    }

    /** Debug HUD: gaps in the field. */
    public static int fieldGaps() {
        return fieldGaps.length;
    }

    /** Debug HUD: gaps currently tracked (faded in or not). */
    public static int trackedGaps() {
        return missingSince.size();
    }

    /**
     * The shader's uniforms, camera-relative: origin (the field's lowest corner; w: blocks a stored
     * 1.0 stands for, 0 without a field), size (blocks; w: seconds, the flow), camera (modulo 4096).
     */
    static float[] uniforms(Vec3 camera) {
        if (!hasField) {
            return new float[12];
        }
        return new float[] {
                (float) (minX - camera.x), (float) (minY - camera.y), (float) (minZ - camera.z), GapField.CAP,
                sizeX * 16.0F, sizeY * 16.0F, sizeZ * 16.0F, (float) ((System.nanoTime() - START) / 1.0e9 % 3600.0),
                (float) (camera.x % 4096.0), (float) (camera.y % 4096.0), (float) (camera.z % 4096.0), 0.0F};
    }

    /** No fog (MaxY fog off, shader pack, other level). */
    static void clear() {
        missingSince = new Long2LongOpenHashMap();
        TERRAIN_BEHIND.clear();
        fieldGaps = new long[0];
        fieldKinds = new int[0];
        hasField = false;
    }

    /** Once per frame while the outer fog is active (render thread), after its measure. */
    static void frame(ClientLevel level, Camera camera) {
        long tick = level.getGameTime();
        if (tick - lastUpdate < UPDATE_TICKS && tick >= lastUpdate) {
            return;
        }
        lastUpdate = tick;
        Vec3 position = camera.getPosition();
        long section = SectionPos.asLong(SectionPos.blockToSectionCoord(Mth.floor(position.x)),
                SectionPos.blockToSectionCoord(Mth.floor(position.y)), SectionPos.blockToSectionCoord(Mth.floor(position.z)));
        if (section != cameraSection) {
            cameraSection = section;
            TERRAIN_BEHIND.clear();
        }

        long now = System.currentTimeMillis();
        Long2LongOpenHashMap stillMissing = new Long2LongOpenHashMap();
        LongArrayList gaps = new LongArrayList();
        IntArrayList kinds = new IntArrayList();
        FogVisibility view = new FogVisibility(level);
        double reach = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        for (long pos : FrontierFog.visibleGaps()) {
            int x = SectionPos.x(pos);
            int y = SectionPos.y(pos);
            int z = SectionPos.z(pos);
            if (!FrontierFog.inShape(x, y, z) || !GapField.nextToTerrain(view, x, y, z)) {
                continue;
            }
            long since = missingSince.getOrDefault(pos, now);
            stillMissing.put(pos, since);
            int fade = Math.round(Mth.clamp((float) (now - since - DELAY_MS) / FADE_MS, 0.0F, 1.0F) * 255.0F);
            if (fade == 0) {
                continue;
            }
            boolean behind = TERRAIN_BEHIND.computeIfAbsent(pos, key -> GapField.terrainBehind(view,
                    position.x, position.y, position.z, x, y, z, reach, minSection, maxSection));
            gaps.add(pos);
            kinds.add((behind ? 256 : 0) | fade);
        }
        missingSince = stillMissing;
        TERRAIN_BEHIND.keySet().retainAll(stillMissing.keySet());

        long[] newGaps = gaps.toLongArray();
        int[] newKinds = kinds.toIntArray();
        if (Arrays.equals(newGaps, fieldGaps) && Arrays.equals(newKinds, fieldKinds)) {
            return;
        }
        fieldGaps = newGaps;
        fieldKinds = newKinds;
        build();
    }

    /** Builds the field around the gaps and uploads it. */
    private static void build() {
        if (fieldGaps.length == 0) {
            hasField = false;
            return;
        }
        int lowX = Integer.MAX_VALUE;
        int lowY = Integer.MAX_VALUE;
        int lowZ = Integer.MAX_VALUE;
        int highX = Integer.MIN_VALUE;
        int highY = Integer.MIN_VALUE;
        int highZ = Integer.MIN_VALUE;
        for (long pos : fieldGaps) {
            lowX = Math.min(lowX, SectionPos.x(pos));
            lowY = Math.min(lowY, SectionPos.y(pos));
            lowZ = Math.min(lowZ, SectionPos.z(pos));
            highX = Math.max(highX, SectionPos.x(pos));
            highY = Math.max(highY, SectionPos.y(pos));
            highZ = Math.max(highZ, SectionPos.z(pos));
        }
        lowX -= GapField.MARGIN;
        lowY -= GapField.MARGIN;
        lowZ -= GapField.MARGIN;
        int nx = highX + GapField.MARGIN - lowX + 1;
        int ny = highY + GapField.MARGIN - lowY + 1;
        int nz = highZ + GapField.MARGIN - lowZ + 1;
        float[] body = new float[nx * ny * nz];
        float[] around = new float[body.length];
        Arrays.fill(body, GapField.CAP + 8.0F);
        Arrays.fill(around, GapField.CAP + 8.0F);
        for (int index = 0; index < fieldGaps.length; index++) {
            long pos = fieldGaps[index];
            int cell = SectionPos.x(pos) - lowX + nx * (SectionPos.y(pos) - lowY + ny * (SectionPos.z(pos) - lowZ));
            // A gap fading in counts as farther: its fog grows from nothing.
            float seed = (1.0F - (fieldKinds[index] & 255) / 255.0F) * GapField.CAP;
            float[] target = (fieldKinds[index] & 256) != 0 ? body : around;
            target[cell] = Math.min(target[cell], seed);
        }
        GapField.chamfer(body, nx, ny, nz);
        GapField.chamfer(around, nx, ny, nz);

        ByteBuffer data = MemoryUtil.memAlloc(body.length * 2);
        try {
            for (int index = 0; index < body.length; index++) {
                data.put(index * 2, GapField.encode(body[index]));
                data.put(index * 2 + 1, GapField.encode(around[index]));
            }
            upload(data, nx, ny, nz);
        } finally {
            MemoryUtil.memFree(data);
        }
        minX = lowX * 16;
        minY = lowY * 16;
        minZ = lowZ * 16;
        sizeX = nx;
        sizeY = ny;
        sizeZ = nz;
        hasField = true;
    }

    private static void upload(ByteBuffer data, int nx, int ny, int nz) {
        int previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + UNIT);
        if (texture == 0) {
            texture = GL11.glGenTextures();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            // Outside the field: every distance at the cap (no gap near).
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameterfv(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_BORDER_COLOR, new float[] {1.0F, 1.0F, 1.0F, 1.0F});
        } else {
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        }
        // Tightly packed rows; vanilla's image uploads leave row length and skips set.
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
        GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_RG8, nx, ny, nz, 0, GL30.GL_RG, GL11.GL_UNSIGNED_BYTE, data);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL13.glActiveTexture(previousUnit);
    }
}
