package com.maxy.client;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

public final class FreeCamera {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double WALK_SPEED = 0.5D;
    private static final double SPRINT_SPEED = 2.0D;
    private static final float MIN_PITCH = -90.0F;
    private static final float MAX_PITCH = 90.0F;
    private static final int TICK_LOG_INTERVAL = 20;

    private static boolean active;
    private static Vec3 position = Vec3.ZERO;
    private static float yaw;
    private static float pitch;
    private static Vec3 savedPlayerPos = Vec3.ZERO;
    private static float savedPlayerYaw;
    private static float savedPlayerPitch;
    private static boolean savedNoGravity;
    private static int tickLogCounter;

    private FreeCamera() {
    }

    public static void toggle(Minecraft mc) {
        if (mc.player == null) {
            return;
        }

        if (active) {
            active = false;
            mc.player.setNoGravity(savedNoGravity);
            mc.player.setDeltaMovement(Vec3.ZERO);
            mc.player.setPos(savedPlayerPos);
            mc.player.setYRot(savedPlayerYaw);
            mc.player.setXRot(savedPlayerPitch);
            mc.player.setOldPosAndRot();
            LOGGER.info("[FreeCamera] toggle active=false playerPos={} playerYaw={} playerPitch={} cameraPos={} cameraYaw={} cameraPitch={}",
                    mc.player.position(), mc.player.getYRot(), mc.player.getXRot(), position, yaw, pitch);
            mc.player.displayClientMessage(Component.translatable("maxy.freecam.off"), true);
        } else {
            savedPlayerPos = mc.player.position();
            savedPlayerYaw = mc.player.getYRot();
            savedPlayerPitch = mc.player.getXRot();
            savedNoGravity = mc.player.isNoGravity();
            position = mc.player.getEyePosition();
            yaw = savedPlayerYaw;
            pitch = savedPlayerPitch;
            active = true;
            tickLogCounter = 0;
            mc.player.setNoGravity(true);
            mc.player.setDeltaMovement(Vec3.ZERO);
            LOGGER.info("[FreeCamera] toggle active=true playerPos={} playerYaw={} playerPitch={} cameraPos={} cameraYaw={} cameraPitch={}",
                    mc.player.position(), mc.player.getYRot(), mc.player.getXRot(), position, yaw, pitch);
            mc.player.displayClientMessage(Component.translatable("maxy.freecam.on"), true);
        }
    }

    public static void reset() {
        active = false;
    }

    public static void tick(Minecraft mc) {
        if (!active || mc.player == null) {
            return;
        }

        mc.player.setDeltaMovement(Vec3.ZERO);
        mc.player.setPos(savedPlayerPos);
        mc.player.setYRot(savedPlayerYaw);
        mc.player.setXRot(savedPlayerPitch);
        mc.player.setOldPosAndRot();

        if (++tickLogCounter % TICK_LOG_INTERVAL == 0) {
            LOGGER.debug("[FreeCamera] tick cameraPos={} cameraYaw={} cameraPitch={} playerPos={} playerYaw={} playerPitch={}",
                    position, yaw, pitch, mc.player.position(), mc.player.getYRot(), mc.player.getXRot());
        }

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

    public static void turn(double mouseDX, double mouseDY, double sensitivity, boolean invertY) {
        if (!active) {
            return;
        }

        double baseSensitivity = sensitivity * 0.6D + 0.2D;
        double scale = baseSensitivity * baseSensitivity * baseSensitivity * 8.0D;
        float yawDelta = (float) (mouseDX * scale);
        float pitchDelta = (float) (mouseDY * scale) * (invertY ? -1.0F : 1.0F);
        yaw = Mth.wrapDegrees(yaw + yawDelta);
        pitch = Mth.clamp(pitch + pitchDelta, MIN_PITCH, MAX_PITCH);
        if (yawDelta != 0.0F || pitchDelta != 0.0F) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                LOGGER.debug("[FreeCamera] turn mouseDX={} mouseDY={} cameraYaw={} cameraPitch={} playerYaw={} playerPitch={}",
                        mouseDX, mouseDY, yaw, pitch, mc.player.getYRot(), mc.player.getXRot());
            } else {
                LOGGER.debug("[FreeCamera] turn mouseDX={} mouseDY={} cameraYaw={} cameraPitch={} player=null",
                        mouseDX, mouseDY, yaw, pitch);
            }
        }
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

    public static void setPositionForTest(Vec3 testPosition) {
        if (!active) {
            throw new IllegalStateException("FreeCamera must be active before setting a test position");
        }

        position = testPosition;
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
