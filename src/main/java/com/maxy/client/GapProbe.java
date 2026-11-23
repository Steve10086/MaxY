package com.maxy.client;

import com.maxy.MaxYMod;
import com.maxy.network.ReceivedSections;
import com.maxy.network.VerticalViewPayload;
import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionRuntime;
import com.maxy.section.VisibilityOrder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Diagnostics (-Dmaxy.diag): how the client classifies the sections its fog's flood fill reaches,
 * checked against the integrated server's own sections. A section the client has not received
 * but calls air while the server holds blocks there is one the fogs cannot see as missing.
 */
final class GapProbe {
    private GapProbe() {
    }

    static void log(ClientLevel level, Camera camera) {
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        int viewRadius = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int verticalRadius = Math.max(0, VerticalViewPayload.clientSections);
        int centerX = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().x));
        int centerY = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().y));
        int centerZ = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().z));
        FogVisibility view = new FogVisibility(level);
        VisibilityOrder.World world = new VisibilityOrder.World() {
            @Override
            public boolean unknown(long pos) {
                int y = SectionPosKey.y(pos);
                return y >= minSection && y <= maxSection
                        && view.sight(SectionPosKey.x(pos), y, SectionPosKey.z(pos)) == FogGrowth.Sight.MISSING;
            }

            @Override
            public int openFaces(long pos) {
                int y = SectionPosKey.y(pos);
                return y >= minSection && y <= maxSection ? view.openFaces(SectionPosKey.x(pos), y, SectionPosKey.z(pos)) : 0;
            }
        };
        Long2IntOpenHashMap depths = VisibilityOrder.depths(
                SectionPosKey.asLong(centerX, centerY, centerZ), viewRadius, verticalRadius + 1, world);

        SectionRuntime runtime = null;
        if (Minecraft.getInstance().getSingleplayerServer() != null) {
            ServerLevel serverLevel = Minecraft.getInstance().getSingleplayerServer().getLevel(level.dimension());
            runtime = serverLevel == null ? null : SectionRuntime.get(serverLevel);
        }
        int visible = 0;
        int missing = 0;
        int missingNextToTerrain = 0;
        int airUnreceived = 0;
        int airButServerBlocks = 0;
        int arrived = 0;
        StringBuilder examples = new StringBuilder();
        for (long pos : depths.keySet()) {
            int x = SectionPosKey.x(pos);
            int y = SectionPosKey.y(pos);
            int z = SectionPosKey.z(pos);
            if (y < minSection || y > maxSection) {
                continue;
            }
            visible++;
            FogGrowth.Sight sight = view.sight(x, y, z);
            boolean received = ReceivedSections.received(x, z, y - minSection);
            if (sight == FogGrowth.Sight.MISSING) {
                missing++;
                if (GapField.nextToTerrain(view, x, y, z)) {
                    missingNextToTerrain++;
                } else if (missing - missingNextToTerrain <= 4) {
                    int top = view.surfaceTopForDiagnostics(x, z);
                    examples.append(" missing[").append(x).append(',').append(y).append(',').append(z)
                            .append(" base=").append(16 * y)
                            .append(" column=").append(ReceivedSections.hasColumn(x, z))
                            .append(" chunk=").append(level.getChunkSource().getChunk(x, z, false) != null)
                            .append(" top=").append(top)
                            .append(" server=").append(serverHasBlocks(runtime, pos) ? "blocks" : "air/none").append(']');
                }
            } else if (received) {
                arrived++;
            } else {
                airUnreceived++;
                if (serverHasBlocks(runtime, pos)) {
                    airButServerBlocks++;
                    if (airButServerBlocks <= 3) {
                        examples.append(" [").append(x).append(',').append(y).append(',').append(z)
                                .append(" column=").append(ReceivedSections.hasColumn(x, z))
                                .append(" top=").append(view.surfaceTopForDiagnostics(x, z)).append(']');
                    }
                }
            }
        }
        MaxYMod.LOGGER.info("[MaxYDiag] probe visible={} arrived={} missing={} missingNextToTerrain={} "
                        + "airUnreceived={} airButServerBlocks={} fieldGaps={}{}",
                visible, arrived, missing, missingNextToTerrain, airUnreceived, airButServerBlocks,
                GapFog.fieldGaps(), examples);
    }

    /** Whether the integrated server has a non-air section at pos (read across threads: diagnostics only). */
    private static boolean serverHasBlocks(SectionRuntime runtime, long pos) {
        if (runtime == null) {
            return false;
        }
        try {
            LevelChunkSection section = runtime.getStoredSection(pos);
            return section != null && !section.hasOnlyAir();
        } catch (RuntimeException raced) {
            return false;
        }
    }
}
