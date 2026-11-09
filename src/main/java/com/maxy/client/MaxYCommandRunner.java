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
    private static final int START_DELAY_TICKS = 60;
    private static final int RESULT_DELAY_TICKS = 40;

    private static int ticks;
    private static boolean sent;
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
        if (!sent && ticks >= START_DELAY_TICKS) {
            sent = true;
            MaxYMod.LOGGER.info("[MaxYCommand] SEND command={}", COMMAND);
            mc.player.connection.sendCommand(COMMAND);
        }

        if (sent && ticks - START_DELAY_TICKS >= TIMEOUT_TICKS) {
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
