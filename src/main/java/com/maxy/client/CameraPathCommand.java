package com.maxy.client;

import com.maxy.MaxYMod;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

/**
 * Filming: {@code /maxycam <x y z> <yaw> <pitch> <seconds>} moves a spectator from where it looks now to the given pose
 * at constant speed, without HUD. Record slowly (chunks keep up) and speed the footage up when editing. Chaining the
 * command with waits makes a repeatable shot.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class CameraPathCommand {
    /** The running move, or null. */
    private static Move move;
    private static int tick;
    private static boolean hudWasHidden;

    private record Move(Vec3 from, Vec3 to, float yaw, float toYaw, float pitch, float toPitch, int ticks) {
        float yawAt(double t) {
            return Mth.rotLerp((float) t, this.yaw, this.toYaw);
        }

        float pitchAt(double t) {
            return Mth.lerp((float) t, this.pitch, this.toPitch);
        }
    }

    private CameraPathCommand() {
    }

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("maxycam")
                .then(Commands.literal("stop").executes(context -> {
                    stop();
                    return 1;
                }))
                .then(Commands.argument("pos", Vec3Argument.vec3())
                        .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                .then(Commands.argument("pitch", FloatArgumentType.floatArg(-90, 90))
                                        .then(Commands.argument("seconds", DoubleArgumentType.doubleArg(0.05))
                                                .executes(context -> {
                                                    LocalPlayer player = Minecraft.getInstance().player;
                                                    if (player == null || !player.isSpectator()) {
                                                        context.getSource().sendFailure(
                                                                Component.literal("maxycam needs spectator mode"));
                                                        return 0;
                                                    }
                                                    start(new Move(player.position(),
                                                            Vec3Argument.getVec3(context, "pos"),
                                                            player.getYRot(),
                                                            FloatArgumentType.getFloat(context, "yaw"),
                                                            player.getXRot(),
                                                            FloatArgumentType.getFloat(context, "pitch"),
                                                            (int) Math.max(1, Math.round(
                                                                    DoubleArgumentType.getDouble(context, "seconds")
                                                                            * 20))));
                                                    return 1;
                                                }))))));
    }

    private static void start(Move next) {
        if (move == null) {
            hudWasHidden = Minecraft.getInstance().options.hideGui;
        }
        Minecraft.getInstance().options.hideGui = true;
        move = next;
        tick = 0;
    }

    private static void stop() {
        if (move != null) {
            Minecraft.getInstance().options.hideGui = hudWasHidden;
            move = null;
        }
    }

    /** One step per tick: the renderer interpolates the position between ticks. */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (move == null || mc.isPaused()) {
            return;
        }
        // One tick after the last step, so that its interpolation has been drawn.
        if (mc.player == null || !mc.player.isSpectator() || tick >= move.ticks) {
            stop();
            return;
        }
        double t = (double) ++tick / move.ticks;
        mc.player.setPos(move.from.lerp(move.to, t));
        mc.player.setDeltaMovement(Vec3.ZERO);
        mc.player.setYRot(move.yawAt(t));
        mc.player.setXRot(move.pitchAt(t));
    }

    /** The local player's rotation is not interpolated between ticks; the camera's is set here per frame. */
    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (move != null && tick > 0) {
            double t = Math.min(1, (tick - 1 + event.getPartialTick()) / move.ticks);
            event.setYaw(move.yawAt(t));
            event.setPitch(move.pitchAt(t));
        }
    }
}
