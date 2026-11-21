package com.maxy.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import com.maxy.MaxYMod;
import com.maxy.network.VerticalViewPayload;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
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

import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

/**
 * The inner fog: fog over each gap inside the clear view, a section of the view that has not
 * arrived (ReceivedSections) while the sections around it have (the outer fog, FrontierFog, covers
 * the generation front itself). Gaps missing for {@link #DELAY_MS} fade in over {@link #FADE_MS};
 * runs of gaps along X merge into one box. Gaps the heightmap shows to be air above the terrain
 * are left out (FrontierFog.KnownAir), and so are gaps none of whose six neighbours arrived with
 * blocks (nothing behind them to hide). Not under shader packs.
 *
 * <p>Drawn in screen space, so any set of boxes becomes one smooth shape: the boxes' projection
 * is drawn into a low-resolution mask ({@link #MASK_WIDTH} pixels wide; shader {@code maxy:gap_mask},
 * each pixel the opacity of its view ray's path through a box, cut at the scene depth), the mask
 * is blurred ({@code maxy:gap_blur}, a separable Gaussian, {@link #BLUR_ROUNDS} rounds) and laid
 * over the scene in the fog colour, upsampled bilinearly ({@code maxy:gap_composite}).</p>
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class GapFog {
    private static final long DELAY_MS = 150L;
    private static final long FADE_MS = 300L;
    /** Blocks the boxes reach over the arrived neighbours: the blur spreads the fog further. */
    private static final float MARGIN = 2.0F;
    /** Opacity per block of path: a section-wide crossing is about 95% fog. */
    private static final float DENSITY = 0.2F;
    private static final int MAX_BOXES = 512;
    private static final int UPDATE_TICKS = 4;
    private static final int MASK_WIDTH = 256;
    /** Mask pixels between blur taps (9 taps); larger spreads the fog further from the gaps. */
    private static final float BLUR_STEP = 1.5F;
    private static final int BLUR_ROUNDS = 2;

    private record Box(int minX, int maxX, int y, int z, float fade) {
    }

    private static ShaderInstance maskShader;
    private static ShaderInstance blurShader;
    private static ShaderInstance compositeShader;
    private static TextureTarget mask;
    private static TextureTarget scratch;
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
                ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "gap_mask"), DefaultVertexFormat.POSITION),
                loaded -> maskShader = loaded);
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "gap_blur"), DefaultVertexFormat.POSITION),
                loaded -> blurShader = loaded);
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "gap_composite"), DefaultVertexFormat.POSITION),
                loaded -> compositeShader = loaded);
    }

    /** After particles: the camera-rotated model-view is set, positions are camera-relative. */
    public static void render(RenderLevelStageEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Camera camera = event.getCamera();
        if (maskShader == null || blurShader == null || compositeShader == null || level == null || camera == null
                || FogControl.shaderPackInUse() || VerticalViewPayload.clientSections < 0) {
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

        RenderTarget main = minecraft.getMainRenderTarget();
        int width = MASK_WIDTH;
        int height = Math.max(1, Math.round((float) MASK_WIDTH * main.height / Math.max(1, main.width)));
        if (mask == null) {
            mask = new TextureTarget(width, height, false, Minecraft.ON_OSX);
            scratch = new TextureTarget(width, height, false, Minecraft.ON_OSX);
            mask.setFilterMode(GL11.GL_LINEAR);
            scratch.setFilterMode(GL11.GL_LINEAR);
        } else if (mask.width != width || mask.height != height) {
            mask.resize(width, height, Minecraft.ON_OSX);
            scratch.resize(width, height, Minecraft.ON_OSX);
        }

        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();

        // 1. The boxes' opacity into the mask, combined by max.
        mask.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
        mask.clear(Minecraft.ON_OSX);
        mask.bindWrite(true);
        RenderSystem.setShader(() -> maskShader);
        RenderSystem.setShaderTexture(0, main.getDepthTextureId());
        maskShader.safeGetUniform("InvProjMat").set(new Matrix4f(RenderSystem.getProjectionMatrix()).invert());
        maskShader.safeGetUniform("OutSize").set((float) width, (float) height);
        maskShader.safeGetUniform("Density").set(DENSITY);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
        RenderSystem.blendEquation(GL14.GL_MAX);
        Vec3 cameraPos = camera.getPosition();
        for (Box box : boxes) {
            float x0 = (float) (SectionPos.sectionToBlockCoord(box.minX()) - MARGIN - cameraPos.x);
            float x1 = (float) (SectionPos.sectionToBlockCoord(box.maxX() + 1) + MARGIN - cameraPos.x);
            float y0 = (float) (SectionPos.sectionToBlockCoord(box.y()) - MARGIN - cameraPos.y);
            float y1 = (float) (SectionPos.sectionToBlockCoord(box.y() + 1) + MARGIN - cameraPos.y);
            float z0 = (float) (SectionPos.sectionToBlockCoord(box.z()) - MARGIN - cameraPos.z);
            float z1 = (float) (SectionPos.sectionToBlockCoord(box.z() + 1) + MARGIN - cameraPos.z);
            maskShader.safeGetUniform("BoxMin").set(x0, y0, z0);
            maskShader.safeGetUniform("BoxMax").set(x1, y1, z1);
            maskShader.safeGetUniform("Fade").set(box.fade());
            BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
            cube(buffer, x0, y0, z0, x1, y1, z1);
            BufferUploader.drawWithShader(buffer.buildOrThrow());
        }
        RenderSystem.blendEquation(GL14.GL_FUNC_ADD);
        RenderSystem.disableBlend();

        // 2. Blur: horizontal into scratch, vertical back into the mask.
        RenderSystem.setShader(() -> blurShader);
        for (int round = 0; round < BLUR_ROUNDS; round++) {
            blurPass(mask, scratch, BLUR_STEP / width, 0.0F);
            blurPass(scratch, mask, 0.0F, BLUR_STEP / height);
        }

        // 3. Over the scene in the fog colour.
        main.bindWrite(true);
        RenderSystem.setShader(() -> compositeShader);
        RenderSystem.setShaderTexture(0, mask.getColorTextureId());
        float[] fogColor = RenderSystem.getShaderFogColor();
        compositeShader.safeGetUniform("FogColor").set(fogColor[0], fogColor[1], fogColor[2], 1.0F);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        screenQuad();
        RenderSystem.disableBlend();

        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
    }

    private static void blurPass(TextureTarget from, TextureTarget to, float stepX, float stepY) {
        to.bindWrite(true);
        RenderSystem.setShaderTexture(0, from.getColorTextureId());
        blurShader.safeGetUniform("Direction").set(stepX, stepY);
        screenQuad();
    }

    private static void screenQuad() {
        BufferBuilder buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        buffer.addVertex(-1.0F, -1.0F, 0.0F);
        buffer.addVertex(1.0F, -1.0F, 0.0F);
        buffer.addVertex(1.0F, 1.0F, 0.0F);
        buffer.addVertex(-1.0F, 1.0F, 0.0F);
        BufferUploader.drawWithShader(buffer.buildOrThrow());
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

    private static final int[][] NEIGHBOURS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /**
     * Whether one of the six neighbours of section {@code (x, y, z)} has arrived with blocks: a gap
     * whose neighbours are all missing or air shows nothing behind it, so fog there only drew a
     * box in the open.
     */
    private static boolean nextToBlocks(ClientLevel level, int x, int y, int z) {
        for (int[] offset : NEIGHBOURS) {
            int nx = x + offset[0];
            int ny = y + offset[1];
            int nz = z + offset[2];
            int index = ny - level.getMinSection();
            if (index < 0 || index >= level.getSectionsCount()
                    || !com.maxy.network.ReceivedSections.received(nx, nz, index)) {
                continue;
            }
            if (level.getChunkSource().getChunk(nx, nz, false) instanceof net.minecraft.world.level.chunk.LevelChunk chunk
                    && !chunk.getSection(index).hasOnlyAir()) {
                return true;
            }
        }
        return false;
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
                    // Outside the outer fog's disc the outer fog covers it already.
                    if (x <= highX && FrontierFog.inDisc(x, z) && !air.shown(x, z, y) && nextToBlocks(level, x, y, z)) {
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
