package com.maxy.client;

import java.util.regex.Pattern;

import com.maxy.MaxYMod;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class MaxYCommandRunner {
    private static final boolean ENABLED = Boolean.getBoolean("maxy.commandRunner");
    private static final String COMMAND = System.getProperty("maxy.command", "");
    private static final String SUCCESS = System.getProperty("maxy.command.success", "");
    private static final String FAILURE = System.getProperty("maxy.command.failure", "");
    private static final int TIMEOUT_TICKS = Integer.getInteger("maxy.command.timeoutTicks", 2400);
    private static final int START_DELAY_TICKS = Integer.getInteger("maxy.command.delayTicks", 60);
    private static final int RESULT_DELAY_TICKS = 40;
    // "a|b|c" sends each command STEP_TICKS apart (e.g. teleport, report); "wait N" holds the next one N more ticks;
    // "camwait" holds it until the camera move (CameraPathCommand) has ended.
    private static final String[] COMMANDS = COMMAND.split("[|;]");
    private static final int STEP_TICKS = Integer.getInteger("maxy.command.stepTicks", 20);

    private static int ticks;
    private static boolean sent;
    private static int sentCount;
    private static int nextAt = START_DELAY_TICKS;
    private static boolean done;
    private static boolean camWait;
    private static int stopAtTick;
    private static String result = "TIMEOUT";
    private static final long HANG_NANOS = 120_000_000_000L;
    private static volatile long lastTick;

    /**
     * A hung client leaves a window that cannot be closed and keeps drawing unthrottled, so an automated run halts
     * itself when game ticks stop (a frozen render thread, or a quit waiting for a server that never stops).
     */
    private static void watch() {
        Thread watchdog = new Thread(() -> {
            while (System.nanoTime() - lastTick < HANG_NANOS) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
            Thread.getAllStackTraces().forEach((thread, stack) -> {
                if (thread.getName().equals("Server thread") || thread.getName().equals("Render thread")) {
                    MaxYMod.LOGGER.error("[MaxYCommand] HANG {}: {}", thread.getName(), java.util.Arrays.toString(stack));
                }
            });
            MaxYMod.LOGGER.error("[MaxYCommand] HANG: no game tick for {} s, halting", HANG_NANOS / 1_000_000_000L);
            Runtime.getRuntime().halt(70);
        }, "maxy-command-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private MaxYCommandRunner() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!ENABLED) {
            return;
        }

        boolean first = lastTick == 0;
        lastTick = System.nanoTime();
        if (first) {
            watch();
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            // Out of the world after commands went out: a disconnect, whose screen would stay open for ever.
            if (sentCount > 0 && !done) {
                MaxYMod.LOGGER.error("[MaxYCommand] RESULT status=DISCONNECTED command={}", COMMAND);
                mc.stop();
            }
            return;
        }

        ticks++;
        if (done) {
            if (ticks >= stopAtTick) {
                mc.stop();
            }
            return;
        }
        if (camWait) {
            if (CameraPathCommand.busy()) {
                nextAt = ticks + STEP_TICKS;
            } else {
                camWait = false;
            }
        }
        if (!sent && !camWait && ticks >= nextAt) {
            String command = COMMANDS[sentCount].trim();
            sentCount++;
            sent = sentCount == COMMANDS.length;
            if (command.equals("camwait")) {
                camWait = true;
                nextAt = ticks + STEP_TICKS;
            } else if (command.startsWith("wait ")) {
                nextAt = ticks + Integer.parseInt(command.substring(5).trim());
            } else {
                nextAt = ticks + STEP_TICKS;
                MaxYMod.LOGGER.info("[MaxYCommand] SEND command={}", command);
                mc.player.connection.sendCommand(command);
            }
        }

        if (sent && ticks - nextAt >= TIMEOUT_TICKS) {
            finish(mc, "TIMEOUT");
        }
    }

    @SubscribeEvent
    public static void onChat(ClientChatReceivedEvent event) {
        if (!ENABLED || done) {
            return;
        }

        String message = event.getMessage().getString();
        MaxYMod.LOGGER.info("[MaxYCommand] CHAT {}", message);
        if (!FAILURE.isBlank() && Pattern.compile(FAILURE).matcher(message).find()) {
            finish(Minecraft.getInstance(), "FAIL " + message);
        } else if (!SUCCESS.isBlank() && Pattern.compile(SUCCESS).matcher(message).find()) {
            finish(Minecraft.getInstance(), "PASS " + message);
        }
    }

    private static void finish(Minecraft mc, String value) {
        if (done) {
            return;
        }

        done = true;
        stopAtTick = ticks + RESULT_DELAY_TICKS;
        result = value;
        MaxYMod.LOGGER.info("[MaxYCommand] RESULT status={} command={}", result, COMMAND);
    }
}
