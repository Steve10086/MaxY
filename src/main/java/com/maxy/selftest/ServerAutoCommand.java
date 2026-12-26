package com.maxy.selftest;

import com.maxy.MaxYMod;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev: a dedicated server that runs one command by itself and stops when its walk is over, for measurements that must not
 * include a client (-Dmaxy.serverCommand="maxy viewwalk ..."; several commands separated by "||"). The command starts once the server has ticked for a while.
 */
@EventBusSubscriber(modid = MaxYMod.MODID)
public final class ServerAutoCommand {
    private static final String COMMAND = System.getProperty("maxy.serverCommand");
    private static final int START_DELAY_TICKS = 200;
    private static boolean started;
    private static boolean ran;
    private static int ticks;

    private ServerAutoCommand() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        started = COMMAND != null && event.getServer().isDedicatedServer();
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        if (!started) {
            return;
        }
        ticks++;
        if (!ran && ticks >= START_DELAY_TICKS) {
            ran = true;
            MaxYMod.LOGGER.info("SERVERCMD run: {}", COMMAND);
            // Several commands: separated by "||", run in order in the same tick.
            for (String command : COMMAND.split("\\|\\|")) {
                event.getServer().getCommands().performPrefixedCommand(event.getServer().createCommandSourceStack(), command.trim());
            }
        } else if (ran && !MaxYViewTest.active() && !MaxYExtremeYTest.active()
                && !MaxYHysteresisTest.active() && !MaxYRingOrder.active()
                && !com.maxy.selftest.bench.MaxYBenchSuite.active()) {
            MaxYMod.LOGGER.info("SERVERCMD done, stopping");
            started = false;
            event.getServer().halt(false);
        }
    }
}
