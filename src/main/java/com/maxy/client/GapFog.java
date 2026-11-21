package com.maxy.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import com.maxy.MaxYMod;
import com.maxy.network.VerticalViewPayload;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * The inner fog: a volume of fog over each gap inside the clear view, a section of the view that
 * has not arrived (ReceivedSections) while the sections around it have (the outer fog, FrontierFog,
 * covers the generation front itself). Gaps missing for {@link #DELAY_MS} fade in over
 * {@link #FADE_MS}; runs of gaps along X merge into one box, widened by {@link #MARGIN} blocks over
 * the arrived neighbours, where the density fades out (no hard box edge). Gaps the heightmap
 * shows to be air above the terrain are left out (FrontierFog.KnownAir). Each box is drawn with shader {@code maxy:gap_fog}: the
 * fog colour with the opacity of the view ray's path through the box. Not under shader packs.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class GapFog {
    private static final long DELAY_MS = 150L;
    private static final long FADE_MS = 300L;
    private static final float MARGIN = 8.0F;
    /** Blocks over which the density fades out toward a box's faces (the margin: gaps stay dense). */
    private static final float SOFT = MARGIN;
    /** Opacity per block of path: a section-wide crossing is about 95% fog. */
    private static final float DENSITY = 0.2F;
    private static final int MAX_BOXES = 512;
    private static final int UPDATE_TICKS = 4;

    private record Box(int minX, int maxX, int y, int z, float fade) {
    }

    private static ShaderInstance shader;
    private static List<Box> boxes = List.of();
    private static Long2LongOpenHashMap missingSince = new Long2LongOpenHashMap();
    private static long lastUpdate = Long.MIN_VALUE / 2;

    private GapFog() {
    }

    /** Debug HUD: boxes drawn per frame. */
    public static int boxCount() {
        return boxes.size();
    }

    /** Debug HUD: gaps currently tracked (missing sections inside the clear view, faded in or not). */
    public static int trackedGaps() {
        return missingSince.size();
    }

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "gap_fog"), DefaultVertexFormat.POSITION),
                loaded -> shader = loaded);
    }

    /** After particles: the camera-rotated model-view is set, positions are camera-relative. */
    public static void render(RenderLevelStageEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Camera camera = event.getCamera();
        if (shader == null || level == null || camera == null || FogControl.shaderPackInUse()
                || VerticalViewPayload.clientSections < 0) {
            return;
        }
        long tick = level.getGameTime();
        if (tick - lastUpdate >= UPDATE_TICKS || tick < lastUpdate) {
            lastUpdate = tick;
            update(level, camera);
        }
        if (boxes.isEmpty()) {
            return;
        }

        Vec3 cameraPos = camera.getPosition();
        RenderSystem.setShader(() -> shader);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        for (Box box : boxes) {
            float x0 = (float) (SectionPos.sectionToBlockCoord(box.minX()) - MARGIN - cameraPos.x);
            float x1 = (float) (SectionPos.sectionToBlockCoord(box.maxX() + 1) + MARGIN - cameraPos.x);
            float y0 = (float) (SectionPos.sectionToBlockCoord(box.y()) - MARGIN - cameraPos.y);
            float y1 = (float) (SectionPos.sectionToBlockCoord(box.y() + 1) + MARGIN - cameraPos.y);
            float z0 = (float) (SectionPos.sectionToBlockCoord(box.z()) - MARGIN - cameraPos.z);
            float z1 = (float) (SectionPos.sectionToBlockCoord(box.z() + 1) + MARGIN - cameraPos.z);
            shader.safeGetUniform("BoxMin").set(x0, y0, z0);
            shader.safeGetUniform("BoxMax").set(x1, y1, z1);
            shader.safeGetUniform("Density").set(DENSITY);
            shader.safeGetUniform("Fade").set(box.fade());
            shader.safeGetUniform("Soft").set(SOFT);
            BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
            cube(buffer, x0, y0, z0, x1, y1, z1);
            BufferUploader.drawWithShader(buffer.buildOrThrow());
        }
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    private static void cube(BufferBuilder buffer, float x0, float y0, float z0, float x1, float y1, float z1) {
        quad(buffer, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        quad(buffer, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
        quad(buffer, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
        quad(buffer, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        quad(buffer, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        quad(buffer, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);
    }

    private static void quad(BufferBuilder buffer, float ax, float ay, float az, float bx, float by, float bz,
            float cx, float cy, float cz, float dx, float dy, float dz) {
        buffer.addVertex(ax, ay, az);
        buffer.addVertex(bx, by, bz);
        buffer.addVertex(cx, cy, cz);
        buffer.addVertex(dx, dy, dz);
    }

    /** The gaps inside the outer fog's clear view, merged along X, nearest first. */
    private static void update(ClientLevel level, Camera camera) {
        int radius = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int verticalRadius = VerticalViewPayload.clientSections;
        int centerX = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().x));
        int centerY = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().y));
        int centerZ = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().z));
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        int[] box = FrontierFog.sectionBox();
        if (box == null) {
            boxes = List.of();
            missingSince.clear();
            return;
        }
        long now = System.currentTimeMillis();
        FrontierFog.KnownAir air = new FrontierFog.KnownAir(level);

        Long2LongOpenHashMap stillMissing = new Long2LongOpenHashMap();
        List<Box> found = new ArrayList<>();
        // Inside the outer fog's box (its faces are fog already), within the view.
        int lowX = Math.max(box[0], centerX - radius);
        int highX = Math.min(box[1], centerX + radius);
        int lowZ = Math.max(box[4], centerZ - radius);
        int highZ = Math.min(box[5], centerZ + radius);
        int lowY = Math.max(Math.max(box[2], centerY - verticalRadius), minSection);
        int highY = Math.min(Math.min(box[3], centerY + verticalRadius), maxSection);
        for (int y = lowY; y <= highY; y++) {
            for (int z = lowZ; z <= highZ; z++) {
                int runStart = Integer.MIN_VALUE;
                float runFade = 1.0F;
                for (int x = lowX; x <= highX + 1; x++) {
                    float fade = 0.0F;
                    if (x <= highX && !air.shown(x, z, y)) {
                        long key = SectionPos.asLong(x, y, z);
                        long since = missingSince.getOrDefault(key, now);
                        stillMissing.put(key, since);
                        fade = Mth.clamp((float) (now - since - DELAY_MS) / FADE_MS, 0.0F, 1.0F);
                    }
                    if (fade > 0.0F) {
                        if (runStart == Integer.MIN_VALUE) {
                            runStart = x;
                            runFade = fade;
                        } else {
                            runFade = Math.min(runFade, fade);
                        }
                    } else if (runStart != Integer.MIN_VALUE) {
                        found.add(new Box(runStart, x - 1, y, z, runFade));
                        runStart = Integer.MIN_VALUE;
                    }
                }
            }
        }
        missingSince = stillMissing;
        found.sort((first, second) -> Double.compare(distance(first, centerX, centerY, centerZ), distance(second, centerX, centerY, centerZ)));
        boxes = found.size() > MAX_BOXES ? List.copyOf(found.subList(0, MAX_BOXES)) : found;
    }

    private static double distance(Box box, int x, int y, int z) {
        double centerX = (box.minX() + box.maxX()) * 0.5;
        return Mth.square(centerX - x) + Mth.square(box.y() - y) + Mth.square(box.z() - z);
    }
}
