package com.maxy.client;

import com.maxy.MaxYMod;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculateDetachedCameraDistanceEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * Deterministic, organic human-like first-person -> third-person-front Elytra gameplay recorder for the MaxY 1.0
 * trailer's Y=1,000,000 sky island showcase.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
final class PlayDemoRecorder {
    private static final int TOTAL_TICKS = 240; // 12.0s @ 20 TPS
    private static final int TOTAL_FRAMES = TOTAL_TICKS * 3; // exact 60fps

    // Natural, relaxed look control points {tick, yaw, pitch} evaluated on a C1 cubic Hermite spline
    // (same continuous-tangent curve as CameraPath — zero high-frequency jitter, smooth flowing arcs).
    private static final double[][] LOOK_KEYS = {
            {0,    -24.0,  10.0},  // matches island reveal swoop end pose
            {16,    42.0,   5.0},  // gentle glance up-right past oak canopy
            {34,   152.0,   9.0},  // smooth arc across back horizon
            {50,   262.0,   7.0},  // glide past hanging lantern
            {66,   338.0,  15.0},  // finish 360 turn, settle softly toward path
            {84,   344.0,  41.0},  // walk to cliff edge & look down at right edge block (1, 999999, 2)
            {106,  345.0,  42.0},  // steady aim while digging #1 & pouring water
            {120,  356.0,  33.0},  // brief natural glance watching water pour out
            {134,  377.0,  41.0},  // smooth turn left to dig block #2 (-1, 999999, 2)
            {150,  369.0,  17.0},  // lift gaze toward open sky & sprint-leap off island
            {172,  368.0,  12.0},  // deploy Elytra & catch the air
            {198,  370.0,   4.0},  // level, graceful glide
            {240,  372.0,   2.0},  // steady glide during panoramic pull-out
    };

    private static boolean active;
    private static boolean showF3;
    private static boolean prevF3;
    private static CameraType prevCameraType;
    private static int tick;
    private static double smoothTick;
    private static int writtenFrames;
    private static CameraRecorder recorder;
    private static float curYaw;
    private static float curPitch;
    private static boolean detached;

    private PlayDemoRecorder() {
    }

    static boolean busy() {
        return active;
    }

    static int teleportSky1m(double x, double y, double z, float yaw, float pitch) {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return 0;
        }
        java.util.UUID id = mc.player.getUUID();
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION,
                ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "maxy_tall"));
        server.execute(() -> {
            ServerPlayer sp = server.getPlayerList().getPlayer(id);
            ServerLevel lvl = server.getLevel(key);
            if (sp != null && lvl != null) {
                sp.teleportTo(lvl, x, y, z, yaw, pitch);
                MaxYMod.LOGGER.info("[MaxYCam] tp1m -> {} ({}, {}, {})", key.location(), x, y, z);
            }
        });
        return 1;
    }

    static int start(String name, boolean f3) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return 0;
        }
        stop();
        showF3 = f3;
        prevF3 = mc.gui.getDebugOverlay().showDebugScreen();
        if (prevF3 != f3) {
            mc.gui.getDebugOverlay().toggleOverlay();
        }
        prevCameraType = mc.options.getCameraType();
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        detached = false;

        mc.options.hideGui = false;
        mc.getToasts().clear();
        player.getInventory().selected = 0;

        tick = 0;
        smoothTick = 0.0;
        writtenFrames = 0;
        double[] init = sampleLook(0.0);
        curYaw = (float) init[0];
        curPitch = (float) init[1];
        player.setYRot(curYaw);
        player.setXRot(curPitch);
        player.setOldPosAndRot();

        recorder = CameraRecorder.start(name, mc.getMainRenderTarget().width, mc.getMainRenderTarget().height);
        if (recorder == null) {
            restoreState(mc);
            return 0;
        }
        active = true;
        MaxYMod.LOGGER.info("[MaxYCam] playdemo start '{}' (f3={}, {} ticks)", name, f3, TOTAL_TICKS);
        return 1;
    }

    static void stop() {
        Minecraft mc = Minecraft.getInstance();
        if (recorder != null) {
            recorder.finish();
            recorder = null;
        }
        if (active) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keySprint.setDown(false);
            restoreState(mc);
            active = false;
            detached = false;
            MaxYMod.LOGGER.info("[MaxYCam] playdemo end");
        }
    }

    private static void restoreState(Minecraft mc) {
        if (mc.gui.getDebugOverlay().showDebugScreen() != prevF3) {
            mc.gui.getDebugOverlay().toggleOverlay();
        }
        if (prevCameraType != null) {
            mc.options.setCameraType(prevCameraType);
        }
    }

    /** C1 cubic Hermite spline through LOOK_KEYS (same chord-slope math as CameraPath, zero shaky jitter). */
    private static double[] sampleLook(double t) {
        int n = LOOK_KEYS.length;
        if (t <= LOOK_KEYS[0][0]) {
            return new double[] {LOOK_KEYS[0][1], LOOK_KEYS[0][2]};
        }
        if (t >= LOOK_KEYS[n - 1][0]) {
            return new double[] {LOOK_KEYS[n - 1][1], LOOK_KEYS[n - 1][2]};
        }
        int i = 0;
        while (i < n - 2 && t > LOOK_KEYS[i + 1][0]) {
            i++;
        }
        double t0 = LOOK_KEYS[i][0];
        double t1 = LOOK_KEYS[i + 1][0];
        double h = t1 - t0;
        double s = (t - t0) / h;
        double s2 = s * s;
        double s3 = s2 * s;
        double h00 = 2 * s3 - 3 * s2 + 1;
        double h10 = s3 - 2 * s2 + s;
        double h01 = -2 * s3 + 3 * s2;
        double h11 = s3 - s2;

        double[] out = new double[2];
        for (int c = 0; c < 2; c++) {
            int col = c + 1;
            int a0 = Math.max(0, i - 1), b0 = Math.min(n - 1, i + 1);
            double m0 = (LOOK_KEYS[b0][col] - LOOK_KEYS[a0][col]) / (LOOK_KEYS[b0][0] - LOOK_KEYS[a0][0]);
            int a1 = Math.max(0, i), b1 = Math.min(n - 1, i + 2);
            double m1 = (LOOK_KEYS[b1][col] - LOOK_KEYS[a1][col]) / (LOOK_KEYS[b1][0] - LOOK_KEYS[a1][0]);
            out[c] = h00 * LOOK_KEYS[i][col] + h10 * h * m0 + h01 * LOOK_KEYS[i + 1][col] + h11 * h * m1;
        }
        return out;
    }

    private static void digBlock(Minecraft mc, BlockPos pos) {
        if (mc.player == null || mc.gameMode == null) {
            return;
        }
        mc.gameMode.startDestroyBlock(pos, Direction.UP);
        mc.player.swing(InteractionHand.MAIN_HAND);
    }

    private static void pourWaterAt(Minecraft mc, BlockPos floorPos) {
        if (mc.player == null || mc.gameMode == null) {
            return;
        }
        Vec3 hitPos = Vec3.atCenterOf(floorPos).add(0.0, 0.5, 0.0);
        BlockHitResult hit = new BlockHitResult(hitPos, Direction.UP, floorPos, false);
        InteractionResult res = mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
        if (!res.consumesAction()) {
            res = mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
        }
        if (res.shouldSwing()) {
            mc.player.swing(InteractionHand.MAIN_HAND);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Pre event) {
        if (!active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            stop();
            return;
        }

        boolean forward = false;
        boolean strafeLeft = false;
        boolean strafeRight = false;
        boolean sprint = false;
        boolean jump = false;

        // Beat 2: Casual walk forward toward edge with tiny human strafe-fidget (ticks 66..80)
        if (tick >= 66 && tick < 80) {
            forward = true;
            if (tick >= 68 && tick < 72) {
                strafeLeft = true;
            }
        }
        // Dig edge block #1: (1, 999999, 2) at tick 92
        if (tick == 92) {
            digBlock(mc, new BlockPos(1, 999999, 2));
        }
        // Switch to water bucket at tick 100
        if (tick == 100) {
            player.getInventory().selected = 1;
        }
        // Pour water into notch at tick 108 -> cascades off edge!
        if (tick == 108) {
            pourWaterAt(mc, new BlockPos(1, 999998, 2));
        }
        // Beat 3: Switch back to shovel at tick 122, tiny human side-step, dig block #2 at tick 136
        if (tick == 122) {
            player.getInventory().selected = 0;
        }
        if (tick >= 124 && tick < 127) {
            strafeRight = true;
        }
        if (tick == 136) {
            digBlock(mc, new BlockPos(-1, 999999, 2));
        }
        // Beat 4: Sprint forward & leap cleanly off the floating island edge (ticks 144..172)
        if (tick >= 144 && tick < 172) {
            forward = true;
            sprint = true;
            if (tick >= 156 && tick < 164) {
                jump = true;
            }
        }
        // Deploy Elytra mid-air cleanly past the island edge (retry at 174 & 176 to guarantee server sync!)
        if ((tick == 174 || tick == 176) && !player.isFallFlying()) {
            player.startFallFlying();
            if (player.connection != null) {
                player.connection.send(new ServerboundPlayerCommandPacket(
                        player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
            }
            IntegratedServer server = mc.getSingleplayerServer();
            if (server != null) {
                java.util.UUID id = player.getUUID();
                server.execute(() -> {
                    ServerPlayer sp = server.getPlayerList().getPlayer(id);
                    if (sp != null && !sp.onGround()) {
                        sp.startFallFlying();
                    }
                });
            }
        }
        // Beat 5: Switch to THIRD_PERSON_FRONT at tick 178 so pulling out frames BOTH the gliding player
        // AND the floating Y=1,000,000 sky island + waterfall right behind them!
        if (tick == 178) {
            mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
            detached = true;
        }

        mc.options.keyUp.setDown(forward);
        mc.options.keyLeft.setDown(strafeLeft);
        mc.options.keyRight.setDown(strafeRight);
        mc.options.keySprint.setDown(sprint);
        mc.options.keyJump.setDown(jump);
        mc.getToasts().clear();

        double[] look = sampleLook(tick);
        curYaw = (float) look[0];
        curPitch = (float) look[1];
        player.setYRot(curYaw);
        player.setXRot(curPitch);

        tick++;
        if (tick > TOTAL_TICKS) {
            stop();
        }
    }

    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (!active) {
            return;
        }
        smoothTick = Math.max(0.0, tick - 1.0 + event.getPartialTick());
        double[] look = sampleLook(smoothTick);
        curYaw = (float) look[0];
        curPitch = (float) look[1];

        Minecraft mc = Minecraft.getInstance();
        if (detached) {
            // THIRD_PERSON_FRONT already faces North (-Z) back toward the player and the floating island!
            // Gently offset yaw slightly and tilt upward (-pitch) as the camera pulls back so the floating
            // island + waterfall stay framed majestically behind the gliding player.
            double u = Math.max(0.0, Math.min(1.0, (smoothTick - 178.0) / 56.0));
            double e = 0.5 - 0.5 * Math.cos(Math.PI * u);
            event.setYaw(event.getYaw() + (float) (8.0 * e));
            event.setPitch(event.getPitch() - (float) (14.0 * e));
        } else {
            event.setYaw(curYaw);
            event.setPitch(curPitch);
        }

        if (mc.player != null) {
            mc.player.setYRot(curYaw);
            mc.player.setXRot(curPitch);
        }
    }

    @SubscribeEvent
    public static void onDetachedDistance(CalculateDetachedCameraDistanceEvent event) {
        if (!active || !detached) {
            return;
        }
        // Smoothly pull camera out in front of the gliding player from 2.5 -> 11.5 blocks
        double u = Math.max(0.0, Math.min(1.0, (smoothTick - 178.0) / 58.0));
        double e = 0.5 - 0.5 * Math.cos(Math.PI * u);
        event.setDistance((float) (2.5 + 9.0 * e));
    }

    @SubscribeEvent
    public static void onRenderGuiLayer(RenderGuiLayerEvent.Pre event) {
        if (!active) {
            return;
        }
        ResourceLocation name = event.getName();
        if (!name.equals(VanillaGuiLayers.DEBUG_OVERLAY)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onFrameEnd(RenderFrameEvent.Post event) {
        if (!active || recorder == null) {
            return;
        }
        int target = Math.min(TOTAL_FRAMES - 1, (int) Math.floor(smoothTick * 3.0));
        while (writtenFrames <= target) {
            if (!recorder.frame(Minecraft.getInstance().getMainRenderTarget())) {
                stop();
                return;
            }
            writtenFrames++;
        }
    }
}
