package com.maxy.client;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

public final class FreeCamera {
    private static final double WALK_SPEED = 0.5D;
    private static final double SPRINT_SPEED = 2.0D;

    private static boolean active;
    private static Vec3 position = Vec3.ZERO;
    private static float yaw;
    private static float pitch;

    private FreeCamera() {
    }

    public static void toggle(Minecraft mc) {
        if (mc.player == null) {
            return;
        }

        active = !active;
        if (active) {
            position = mc.player.getEyePosition();
            yaw = mc.player.getYRot();
            pitch = mc.player.getXRot();
        }

        mc.player.displayClientMessage(
                Component.literal("MaxY free camera: " + (active ? "ON" : "OFF")), true);
    }

    public static void tick(Minecraft mc) {
        if (!active || mc.player == null) {
            return;
        }

        yaw = mc.player.getYRot();
        pitch = mc.player.getXRot();

        double forward = (mc.options.keyUp.isDown() ? 1.0D : 0.0D)
                - (mc.options.keyDown.isDown() ? 1.0D : 0.0D);
        double strafe = (mc.options.keyRight.isDown() ? 1.0D : 0.0D)
                - (mc.options.keyLeft.isDown() ? 1.0D : 0.0D);
        double vertical = (mc.options.keyJump.isDown() ? 1.0D : 0.0D)
                - (mc.options.keyShift.isDown() ? 1.0D : 0.0D);
        if (forward == 0.0D && strafe == 0.0D && vertical == 0.0D) {
            return;
        }

        Vec3 look = Vec3.directionFromRotation(pitch, yaw);
        double yawRadians = Math.toRadians(yaw);
        Vec3 right = new Vec3(-Math.cos(yawRadians), 0.0D, -Math.sin(yawRadians));
        Vec3 movement = look.scale(forward)
                .add(right.scale(strafe))
                .add(0.0D, vertical, 0.0D);
        if (movement.lengthSqr() > 1.0D) {
            movement = movement.normalize();
        }

        double speed = mc.options.keySprint.isDown() ? SPRINT_SPEED : WALK_SPEED;
        position = position.add(movement.scale(speed));
    }

    public static void applyToCamera(Camera camera) {
        if (!active || !(camera instanceof CameraHooks hooks)) {
            return;
        }

        hooks.maxy$setPosition(position);
        hooks.maxy$setRotation(yaw, pitch, 0.0F);
    }

    public static boolean isActive() {
        return active;
    }

    public static Vec3 getPosition() {
        return position;
    }

    public static float getYaw() {
        return yaw;
    }

    public static float getPitch() {
        return pitch;
    }

    public interface CameraHooks {
        void maxy$setPosition(Vec3 position);

        void maxy$setRotation(float yaw, float pitch, float roll);
    }
}
