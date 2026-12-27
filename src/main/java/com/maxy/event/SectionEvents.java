package com.maxy.event;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.command.MaxYCommands;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.Visibility;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

@EventBusSubscriber(modid = MaxYMod.MODID)
public final class SectionEvents {
    private SectionEvents() {
    }

    /** Before levels load: MaxY's own column windows for vanilla's overworld-family generators. */
    @SubscribeEvent
    public static void onServerAboutToStart(net.neoforged.neoforge.event.server.ServerAboutToStartEvent event) {
        com.maxy.section.generation.VanillaColumnWindows.registerFor(event.getServer().registryAccess());
        com.maxy.world.MaxYWorldTypes.bind(event.getServer().registryAccess(),
                event.getServer().getWorldData().worldGenOptions().seed());
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        SectionRuntime.onServerStarted(event.getServer());
    }

    @SubscribeEvent
    public static void onServerTickPost(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        SectionRuntime.crashIfRequested();
    }

    /**
     * Entering a dimension whose noise range MaxY refuses: the travel is cancelled, so the player
     * stays where they were, players are saved there, and the server crashes on its next tick.
     */
    @SubscribeEvent
    public static void onTravelToDimension(net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel target = player.server.getLevel(event.getDimension());
        SectionRuntime runtime = target == null ? null : SectionRuntime.get(target);
        String violation = runtime == null ? null : runtime.noiseRangeViolation();
        if (violation == null) {
            return;
        }
        event.setCanceled(true);
        player.server.getPlayerList().saveAll();
        SectionRuntime.requestCrash(violation + " Player " + player.getGameProfile().getName()
                + " was kept at " + player.blockPosition() + " in " + player.level().dimension().location() + ".");
    }

    /** Logging in inside a refused dimension (saved there earlier): moved to the overworld spawn first. */
    @SubscribeEvent
    public static void onPlayerLoggedInRefusedDimension(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(player.serverLevel());
        String violation = runtime == null ? null : runtime.noiseRangeViolation();
        if (violation == null) {
            return;
        }
        ServerLevel overworld = player.server.overworld();
        net.minecraft.core.BlockPos spawn = overworld.getSharedSpawnPos();
        player.teleportTo(overworld, spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, player.getYRot(), player.getXRot());
        player.server.getPlayerList().saveAll();
        SectionRuntime.requestCrash(violation + " Player " + player.getGameProfile().getName()
                + " was in that dimension at login and was moved to the overworld spawn.");
    }

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            SectionRuntime.onLevelLoad(level);
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            SectionRuntime.onLevelUnload(level);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        SectionRuntime.onServerStopping();
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk) {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                runtime.onChunkLoad(chunk);
            }
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk) {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                if (com.maxy.section.MaxYMeasure.ENABLED) {
                    long unloadStart = System.nanoTime(); // TEMP measurement (remove after)
                    runtime.onChunkUnload(chunk);
                    com.maxy.section.MaxYMeasure.UNLOAD_NANOS.addAndGet(System.nanoTime() - unloadStart);
                    com.maxy.section.MaxYMeasure.UNLOAD_COUNT.incrementAndGet();
                } else {
                    runtime.onChunkUnload(chunk);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            return;
        }

        Entity entity = event.getEntity();
        long sectionPos = SectionPos.asLong(entity.blockPosition());
        if (runtime.isActive(sectionPos)) {
            runtime.queueVisibility(sectionPos, Visibility.TICKING);
            runtime.queueEntityActivation(entity);
        } else {
            runtime.queueVisibility(sectionPos, Visibility.HIDDEN);
        }
    }

    @SubscribeEvent
    public static void onEntityEnteringSection(EntityEvent.EnteringSection event) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        Entity entity = event.getEntity();
        if (entity instanceof ServerPlayer || entity.isAlwaysTicking()) {
            return;
        }

        if (!(entity.level() instanceof ServerLevel level)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            return;
        }

        long sectionPos = event.getPackedNewPos();
        boolean active = runtime.isActive(sectionPos);
        if (active) {
            runtime.queueVisibility(sectionPos, Visibility.TICKING);
            runtime.queueEntityActivation(entity);
        } else {
            runtime.queueVisibility(sectionPos, Visibility.HIDDEN);
            runtime.scheduleEntityExtraction(sectionPos);
        }
    }

    @SubscribeEvent
    public static void onEntityTickPre(EntityTickEvent.Pre event) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        Entity entity = event.getEntity();
        if (entity instanceof ServerPlayer || entity.isAlwaysTicking()) {
            return;
        }

        if (!(entity.level() instanceof ServerLevel level)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            return;
        }

        if (!runtime.isActive(SectionPos.asLong(entity.blockPosition()))) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (event.getLevel() instanceof ServerLevel level) {
            SectionRuntime runtime = SectionRuntime.get(level);
            if (runtime != null) {
                if (com.maxy.section.MaxYMeasure.ENABLED) {
                    long maxyTickStart = System.nanoTime(); // TEMP measurement (remove after)
                    runtime.tick();
                    com.maxy.section.MaxYMeasure.MAXY_TICK_NANOS.addAndGet(System.nanoTime() - maxyTickStart);
                } else {
                    runtime.tick();
                }
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SectionRuntime runtime = SectionRuntime.get(player.serverLevel());
            if (runtime != null) {
                runtime.updateView(player, SectionPos.asLong(player.blockPosition()));
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SectionRuntime runtime = SectionRuntime.get(player.serverLevel());
            if (runtime != null) {
                runtime.removeView(player.getUUID());
            }
        }
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        MaxYCommands.register(event.getDispatcher());
    }
}
