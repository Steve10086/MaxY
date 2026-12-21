package com.maxy.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

/**
 * Filming, spectator only, HUD hidden while a move runs (and while an actor stands).
 * <ul>
 * <li>{@code /maxycam <x y z> <yaw> <pitch> <seconds>}: a straight move from where the camera is to the pose.</li>
 * <li>{@code /maxycam path add [<x y z> <yaw> <pitch> [<speed>]]} (no arguments: where the camera is), {@code path clear},
 * {@code path go <seconds>}: a smooth curve from where the camera is through the added waypoints. Speeds are relative
 * (default 1) and eased from one waypoint to the next; the whole path takes {@code seconds}.</li>
 * <li>{@code /maxycam actor [<x y z> <yaw>]}, {@code actor clear}: a client-side stand-in of the player (the camera
 * itself is an invisible spectator), standing still.</li>
 * <li>{@code /maxycam orbit <seconds> <from> <to> <radius> <height> [<radiusTo> <heightTo>]}: around the actor,
 * always looking at it. Angles are the camera's yaw (0 = looking south, the camera north of the actor); height is
 * the camera's eye above the actor's feet.</li>
 * <li>{@code /maxycam record <name>}: the next move is filmed frame by frame into {@code recordings/<name>.mp4}
 * (CameraRecorder): the camera then advances per frame, not per tick, so the video is smooth at any frame rate.</li>
 * <li>{@code /maxycam stop}.</li>
 * </ul>
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class CameraPathCommand {
    private static final int ACTOR_ID = -0x4D4158;
    /** Where the orbit camera looks: the actor's head. */
    private static final double LOOK_HEIGHT = 1.5;
    /** Degrees between generated orbit waypoints. */
    private static final double ORBIT_STEP = 10;
    /** A filmed move holds its first and last pose this many frames (room for cuts). */
    private static final int HOLD_FRAMES = 30;

    /** The running move, or null. */
    private static CameraPath move;
    private static int moveTicks;
    private static int tick;
    private static boolean hudWasHidden;
    private static final List<double[]> WAYPOINTS = new ArrayList<>();
    private static Vec3 actor;
    private static String recordNext;
    private static CameraRecorder recorder;
    private static int frame;
    private static int frames;
    /** A filmed frame slower than this is logged (where the real frame rate drops). */
    private static final long SLOW_FRAME_NANOS = 50_000_000L;
    private static long lastFrameNanos;
    private static double[] framePose;

    private CameraPathCommand() {
    }

    /** Whether a move is running (MaxYCommandRunner's {@code camwait}). */
    public static boolean busy() {
        return move != null || PlayDemoRecorder.busy();
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("maxycam")
                .then(Commands.literal("stop").executes(context -> {
                    stop();
                    PlayDemoRecorder.stop();
                    return 1;
                }))
                .then(Commands.literal("playdemo")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("f3", BoolArgumentType.bool()).executes(context ->
                                        PlayDemoRecorder.start(
                                                StringArgumentType.getString(context, "name"),
                                                BoolArgumentType.getBool(context, "f3"))))))
                .then(Commands.literal("tp1m")
                        .then(Commands.argument("x", DoubleArgumentType.doubleArg())
                                .then(Commands.argument("y", DoubleArgumentType.doubleArg())
                                        .then(Commands.argument("z", DoubleArgumentType.doubleArg())
                                                .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                                        .then(Commands.argument("pitch", FloatArgumentType.floatArg()).executes(context ->
                                                                PlayDemoRecorder.teleportSky1m(
                                                                        DoubleArgumentType.getDouble(context, "x"),
                                                                        DoubleArgumentType.getDouble(context, "y"),
                                                                        DoubleArgumentType.getDouble(context, "z"),
                                                                        FloatArgumentType.getFloat(context, "yaw"),
                                                                        FloatArgumentType.getFloat(context, "pitch")))))))))
                .then(Commands.literal("record")
                        .then(Commands.argument("name", StringArgumentType.word()).executes(context -> {
                            recordNext = StringArgumentType.getString(context, "name");
                            return 1;
                        })))
                .then(Commands.literal("actor")
                        .executes(context -> {
                            LocalPlayer player = spectator(context);
                            return player == null ? 0 : placeActor(player.position(), player.getYRot());
                        })
                        .then(Commands.literal("clear").executes(context -> {
                            removeActor();
                            return 1;
                        }))
                        .then(Commands.argument("pos", Vec3Argument.vec3())
                                .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                        .executes(context -> placeActor(Vec3Argument.getVec3(context, "pos"),
                                                FloatArgumentType.getFloat(context, "yaw"))))))
                .then(Commands.literal("orbit")
                        .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(0.05))
                                .then(Commands.argument("from", DoubleArgumentType.doubleArg())
                                        .then(Commands.argument("to", DoubleArgumentType.doubleArg())
                                                .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5))
                                                        .then(Commands.argument("height", DoubleArgumentType.doubleArg())
                                                                .executes(context -> orbit(context, false))
                                                                .then(Commands.argument("radiusTo", DoubleArgumentType.doubleArg(0.5))
                                                                        .then(Commands.argument("heightTo", DoubleArgumentType.doubleArg())
                                                                                .executes(context -> orbit(context, true))))))))))
                .then(Commands.literal("path")
                        .then(Commands.literal("clear").executes(context -> {
                            WAYPOINTS.clear();
                            return 1;
                        }))
                        .then(Commands.literal("add")
                                .executes(context -> {
                                    LocalPlayer player = spectator(context);
                                    return player == null ? 0 : add(context, poseOf(player));
                                })
                                .then(Commands.argument("pos", Vec3Argument.vec3())
                                        .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                                .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90, 90))
                                                        .executes(context -> add(context, targetOf(context)))
                                                        .then(Commands.argument("speed", DoubleArgumentType.doubleArg(0.001))
                                                                .executes(context -> add(context, withSpeed(targetOf(context),
                                                                        DoubleArgumentType.getDouble(context, "speed")))))))))
                        .then(Commands.literal("go")
                                .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(0.05))
                                        .executes(context -> {
                                            LocalPlayer player = spectator(context);
                                            if (player == null) {
                                                return 0;
                                            }
                                            if (WAYPOINTS.isEmpty()) {
                                                context.getSource().sendFailure(Component.literal("no waypoints: path add"));
                                                return 0;
                                            }
                                            List<double[]> poses = new ArrayList<>();
                                            // The camera starts at the first waypoint's speed.
                                            poses.add(WAYPOINTS.get(0).length > 5
                                                    ? withSpeed(poseOf(player), WAYPOINTS.get(0)[5]) : poseOf(player));
                                            poses.addAll(WAYPOINTS);
                                            return go(context, poses.toArray(double[][]::new));
                                        }))))
                .then(Commands.argument("pos", Vec3Argument.vec3())
                        .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90, 90))
                                        .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(0.05))
                                                .executes(context -> {
                                                    LocalPlayer player = spectator(context);
                                                    return player == null ? 0
                                                            : go(context, new double[][] {poseOf(player), targetOf(context)});
                                                }))))));
    }

    private static LocalPlayer spectator(CommandContext<CommandSourceStack> context) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || !player.isSpectator()) {
            context.getSource().sendFailure(Component.literal("maxycam needs spectator mode"));
            return null;
        }
        return player;
    }

    private static double[] poseOf(LocalPlayer player) {
        return new double[] {player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot()};
    }

    private static double[] targetOf(CommandContext<CommandSourceStack> context) {
        Vec3 pos = Vec3Argument.getVec3(context, "pos");
        return new double[] {pos.x, pos.y, pos.z, FloatArgumentType.getFloat(context, "yaw"),
                FloatArgumentType.getFloat(context, "pitch")};
    }

    private static double[] withSpeed(double[] pose, double speed) {
        double[] out = Arrays.copyOf(pose, 6);
        out[5] = speed;
        return out;
    }

    private static int add(CommandContext<CommandSourceStack> context, double[] pose) {
        WAYPOINTS.add(pose);
        context.getSource().sendSuccess(() -> Component.literal("waypoint " + WAYPOINTS.size()), false);
        return 1;
    }

    private static int placeActor(Vec3 pos, float yaw) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return 0;
        }
        removeActor();
        GameProfile profile = new GameProfile(UUID.randomUUID(), mc.player.getGameProfile().getName());
        RemotePlayer stand = new RemotePlayer(level, profile) {
            {
                // Hat, jacket, sleeves and trousers layers, as the player shows them.
                this.entityData.set(DATA_PLAYER_MODE_CUSTOMISATION, (byte) 0x7F);
            }

            @Override
            public PlayerSkin getSkin() {
                LocalPlayer self = Minecraft.getInstance().player;
                return self != null ? self.getSkin() : super.getSkin();
            }
        };
        stand.setId(ACTOR_ID);
        stand.moveTo(pos.x, pos.y, pos.z, yaw, 0);
        stand.setYHeadRot(yaw);
        stand.yHeadRotO = yaw;
        stand.yBodyRot = yaw;
        stand.yBodyRotO = yaw;
        level.addEntity(stand);
        actor = pos;
        mc.options.hideGui = true;
        return 1;
    }

    private static void removeActor() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            mc.level.removeEntity(ACTOR_ID, Entity.RemovalReason.DISCARDED);
        }
        actor = null;
    }

    private static int orbit(CommandContext<CommandSourceStack> context, boolean changing) {
        LocalPlayer player = spectator(context);
        if (player == null) {
            return 0;
        }
        if (actor == null) {
            context.getSource().sendFailure(Component.literal("no actor: maxycam actor"));
            return 0;
        }
        double from = DoubleArgumentType.getDouble(context, "from");
        double to = DoubleArgumentType.getDouble(context, "to");
        double radius = DoubleArgumentType.getDouble(context, "radius");
        double height = DoubleArgumentType.getDouble(context, "height");
        double radiusTo = changing ? DoubleArgumentType.getDouble(context, "radiusTo") : radius;
        double heightTo = changing ? DoubleArgumentType.getDouble(context, "heightTo") : height;
        double[][] poses = orbitPoses(actor, player.getEyeHeight(), from, to, radius, height, radiusTo, heightTo);
        // The camera starts on the orbit, not where it happens to be.
        player.moveTo(poses[0][0], poses[0][1], poses[0][2], (float) poses[0][3], (float) poses[0][4]);
        return go(context, poses);
    }

    /** Feet poses of a camera circling {@code center} at yaws {@code from..to}, eyes looking at its head. */
    static double[][] orbitPoses(Vec3 center, double eyeHeight, double from, double to,
            double radius, double height, double radiusTo, double heightTo) {
        int legs = Math.max(1, (int) Math.ceil(Math.abs(to - from) / ORBIT_STEP));
        double[][] poses = new double[legs + 1][];
        for (int i = 0; i <= legs; i++) {
            double f = (double) i / legs;
            double yaw = from + (to - from) * f;
            double r = radius + (radiusTo - radius) * f;
            double h = height + (heightTo - height) * f;
            double radians = Math.toRadians(yaw);
            double pitch = -Math.toDegrees(Math.atan2(LOOK_HEIGHT - h, r));
            poses[i] = new double[] {center.x + r * Math.sin(radians), center.y + h - eyeHeight,
                    center.z - r * Math.cos(radians), yaw, pitch};
        }
        return poses;
    }

    private static int go(CommandContext<CommandSourceStack> context, double[][] poses) {
        CameraPath path = new CameraPath(poses);
        double seconds = DoubleArgumentType.getDouble(context, "seconds");
        context.getSource().sendSuccess(() -> Component.literal(String.format(
                "%d poses, %.0f blocks, %.1f blocks/s", poses.length, path.length(), path.length() / seconds)), false);
        stopRecording();
        if (recordNext != null) {
            Minecraft mc = Minecraft.getInstance();
            recorder = CameraRecorder.start(recordNext, mc.getMainRenderTarget().width, mc.getMainRenderTarget().height);
            recordNext = null;
            frame = 0;
            frames = (int) Math.max(1, Math.round(seconds * CameraRecorder.FPS));
        }
        start(path, (int) Math.max(1, Math.round(seconds * 20)));
        return 1;
    }

    private static void start(CameraPath next, int ticks) {
        if (move == null) {
            hudWasHidden = Minecraft.getInstance().options.hideGui;
        }
        Minecraft.getInstance().options.hideGui = true;
        move = next;
        moveTicks = ticks;
        tick = 0;
        MaxYMod.LOGGER.info("[MaxYCam] start {} ticks{}", ticks, recorder != null ? ", recording " + recorder.name() : "");
    }

    private static void stop() {
        stopRecording();
        if (move != null) {
            Minecraft.getInstance().options.hideGui = hudWasHidden || actor != null;
            move = null;
            framePose = null;
            MaxYMod.LOGGER.info("[MaxYCam] end");
        }
    }

    private static void stopRecording() {
        if (recorder != null) {
            recorder.finish();
            recorder = null;
        }
    }

    private static void place(LocalPlayer player, double[] pose) {
        player.setPos(pose[0], pose[1], pose[2]);
        player.setDeltaMovement(Vec3.ZERO);
        player.setYRot((float) pose[3]);
        player.setXRot((float) pose[4]);
    }

    /** One step per tick: the renderer interpolates the position between ticks. Filmed moves step per frame instead. */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (move == null || mc.isPaused()) {
            return;
        }
        if (mc.player == null || !mc.player.isSpectator()) {
            stop();
            return;
        }
        if (recorder != null) {
            return;
        }
        // One tick after the last step, so that its interpolation has been drawn.
        if (tick >= moveTicks) {
            stop();
            return;
        }
        place(mc.player, move.at((double) ++tick / moveTicks));
    }

    /** A filmed move: this frame's pose, with no interpolation from the last tick. */
    @SubscribeEvent
    public static void onFrameStart(RenderFrameEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (recorder == null || move == null || mc.player == null) {
            return;
        }
        int moving = Math.max(0, Math.min(frames, frame - HOLD_FRAMES));
        framePose = move.at((double) moving / frames);
        place(mc.player, framePose);
        mc.player.setOldPosAndRot();
    }

    @SubscribeEvent
    public static void onFrameEnd(RenderFrameEvent.Post event) {
        if (recorder == null || framePose == null) {
            return;
        }
        long now = System.nanoTime();
        if (frame > 0 && now - lastFrameNanos > SLOW_FRAME_NANOS) {
            MaxYMod.LOGGER.info("[MaxYCam] slow frame {}: {} ms", frame, (now - lastFrameNanos) / 1_000_000);
        }
        lastFrameNanos = now;
        if (!recorder.frame(Minecraft.getInstance().getMainRenderTarget()) || ++frame > frames + 2 * HOLD_FRAMES) {
            stop();
        }
    }

    /** The local player's rotation is not interpolated between ticks; the camera's is set here per frame. */
    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        double[] pose = framePose;
        if (pose == null && move != null && tick > 0 && recorder == null) {
            pose = move.at((tick - 1 + event.getPartialTick()) / moveTicks);
        }
        if (pose != null) {
            event.setYaw((float) pose[3]);
            event.setPitch((float) pose[4]);
        }
    }
}
