package com.maxy.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import com.maxy.Config;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

public final class SectionDebugRenderer {
    private static final int HORIZONTAL_RADIUS = 2;
    private static final int VERTICAL_RADIUS = 2;
    private static final float RED = 0.2F;
    private static final float GREEN = 0.9F;
    private static final float BLUE = 1.0F;
    private static final float ALPHA = 0.35F;

    private SectionDebugRenderer() {
    }

    public static void render(RenderLevelStageEvent event) {
        if (!Config.DEBUG_SECTION_BORDERS.get()) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }

        Camera camera = event.getCamera();
        PoseStack pose = event.getPoseStack();
        if (camera == null || pose == null) {
            return;
        }

        Vec3 cameraPos = camera.getPosition();
        int centerX = SectionPos.posToSectionCoord(cameraPos.x);
        int centerY = SectionPos.posToSectionCoord(cameraPos.y);
        int centerZ = SectionPos.posToSectionCoord(cameraPos.z);
        int minSectionY = level.getMinSection();
        int maxSectionY = level.getMaxSection();
        int lowY = Math.max(minSectionY, centerY - VERTICAL_RADIUS);
        int highY = Math.min(maxSectionY - 1, centerY + VERTICAL_RADIUS);

        VertexConsumer consumer = mc.renderBuffers().bufferSource().getBuffer(RenderType.lines());
        boolean drewAny = false;

        for (int offsetX = -HORIZONTAL_RADIUS; offsetX <= HORIZONTAL_RADIUS; offsetX++) {
            int chunkX = centerX + offsetX;
            for (int offsetZ = -HORIZONTAL_RADIUS; offsetZ <= HORIZONTAL_RADIUS; offsetZ++) {
                int chunkZ = centerZ + offsetZ;
                ChunkAccess chunkAccess = level.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
                if (!(chunkAccess instanceof LevelChunk chunk)) {
                    continue;
                }

                for (int sectionY = lowY; sectionY <= highY; sectionY++) {
                    int sectionIndex = chunk.getSectionIndexFromSectionY(sectionY);
                    if (sectionIndex < 0 || sectionIndex >= chunk.getSectionsCount()) {
                        continue;
                    }

                    LevelChunkSection section = com.maxy.section.ColumnSections.readOnlySection(chunk, sectionIndex);
                    if (section.hasOnlyAir()) {
                        continue;
                    }

                    double minX = SectionPos.sectionToBlockCoord(chunkX);
                    double minY = SectionPos.sectionToBlockCoord(sectionY);
                    double minZ = SectionPos.sectionToBlockCoord(chunkZ);
                    AABB box = new AABB(
                            minX, minY, minZ,
                            minX + 16.0D, minY + 16.0D, minZ + 16.0D)
                            .move(-cameraPos.x, -cameraPos.y, -cameraPos.z);
                    LevelRenderer.renderLineBox(pose, consumer, box, RED, GREEN, BLUE, ALPHA);
                    drewAny = true;
                }
            }
        }

        if (drewAny) {
            mc.renderBuffers().bufferSource().endBatch(RenderType.lines());
        }
    }
}
