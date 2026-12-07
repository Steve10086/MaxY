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
    // "a|b|c" sends each command STEP_TICKS apart (e.g. teleport, report); "wait N" holds the next one N more ticks.
    private static final String[] COMMANDS = COMMAND.split("[|;]");
    private static final int STEP_TICKS = Integer.getInteger("maxy.command.stepTicks", 20);

    private static int ticks;
    private static boolean sent;
    private static int sentCount;
    private static int nextAt = START_DELAY_TICKS;
    private static boolean done;
    private static int stopAtTick;
    private static String result = "TIMEOUT";

    private MaxYCommandRunner() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!ENABLED) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }

        ticks++;
        if (done) {
            if (ticks >= stopAtTick) {
                mc.stop();
            }
            return;
        }
        if (!sent && ticks >= nextAt) {
            String command = COMMANDS[sentCount].trim();
            sentCount++;
            sent = sentCount == COMMANDS.length;
            if (command.startsWith("wait ")) {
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
