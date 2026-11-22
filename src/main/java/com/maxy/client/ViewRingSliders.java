package com.maxy.client;

import java.util.function.IntConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/** The outer and far ring sliders, beside the inner ring (the vanilla view distance slider) in video settings. */
public final class ViewRingSliders {
    private ViewRingSliders() {
    }

    /** Sodium's video options (optional mod: matched by name, not by type). */
    private static final String SODIUM_OPTIONS = "net.caffeinemc.mods.sodium.client.gui.SodiumOptionsGUI";

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        if (screen instanceof VideoSettingsScreen) {
            // Vanilla video settings: beside the inner ring slider (the vanilla view distance).
            int y = screen.height - 52;
            int left = screen.width / 2 - 155;
            addSliders(event, left, y, left + 160, y);
        } else if (SODIUM_OPTIONS.equals(screen.getClass().getName())) {
            // Sodium's video options: its render distance slider is the inner ring; these sit beside it.
            addSliders(event, 10, screen.height - 80, 10, screen.height - 56);
        }
    }

    private static void addSliders(ScreenEvent.Init.Post event, int outerX, int outerY, int farX, int farY) {
        event.addListener(new Slider(outerX, outerY, Component.translatable("maxy.view_ring.outer"),
                ViewRingSettings.outer(), ViewRingSettings::setOuter));
        event.addListener(new Slider(farX, farY, Component.translatable("maxy.view_ring.far"),
                ViewRingSettings.far(), ViewRingSettings::setFar));
    }

    /** Leaving the video options applies the inner ring too: the options are broadcast and the rings sent. */
    public static void onScreenClosing(ScreenEvent.Closing event) {
        Screen screen = event.getScreen();
        if (screen instanceof VideoSettingsScreen || SODIUM_OPTIONS.equals(screen.getClass().getName())) {
            Minecraft.getInstance().options.broadcastOptions();
            ViewRingSettings.sendToServer();
        }
    }

    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        ViewRingSettings.sendToServer();
    }

    private static final class Slider extends AbstractSliderButton {
        private final Component label;
        private final IntConsumer onChange;

        Slider(int x, int y, Component label, int chunks, IntConsumer onChange) {
            super(x, y, 150, 20, label, toValue(chunks));
            this.label = label;
            this.onChange = onChange;
            updateMessage();
        }

        private static double toValue(int chunks) {
            return (chunks - ViewRingSettings.min()) / (double) (ViewRingSettings.max() - ViewRingSettings.min());
        }

        private int chunks() {
            return ViewRingSettings.min()
                    + (int) Math.round(this.value * (ViewRingSettings.max() - ViewRingSettings.min()));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(this.label.getString() + ": " + chunks()));
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(chunks());
        }
    }
}
