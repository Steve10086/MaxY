package com.maxy.client;

import java.util.function.IntConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/** The outer and far ring sliders, beside the inner ring (the vanilla view distance slider) in video settings. */
public final class ViewRingSliders {
    private ViewRingSliders() {
    }

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof VideoSettingsScreen screen)) {
            return;
        }
        int y = screen.height - 52;
        int left = screen.width / 2 - 155;
        event.addListener(new Slider(left, y, Component.translatable("maxy.view_ring.outer"),
                ViewRingSettings.outer(), ViewRingSettings::setOuter));
        event.addListener(new Slider(left + 160, y, Component.translatable("maxy.view_ring.far"),
                ViewRingSettings.far(), ViewRingSettings::setFar));
    }

    /** Leaving video settings applies the inner ring too: the options are broadcast and the rings sent. */
    public static void onScreenClosing(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof VideoSettingsScreen) {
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
