package com.maxy.client;

import net.minecraft.world.level.ChunkPos;

/** The chunk the client chunk cache is dropping (ClientChunkDropMixin; render thread only), or null. */
public final class ClientChunkDrop {
    public static ChunkPos dropping;

    private ClientChunkDrop() {
    }
}
