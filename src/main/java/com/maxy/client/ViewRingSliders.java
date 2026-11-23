package com.maxy.client;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import com.maxy.MaxYMod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * The outer and far ring options, beside the inner ring (the vanilla view distance) in the video
 * settings: as two more of vanilla's options in its video settings list (ViewRingOptionsMixin$Vanilla),
 * and as two more of Sodium's options in the group of its view distance (ViewRingOptionsMixin$Sodium).
 * Sodium is optional and MaxY does not compile against it: its option classes are reached by name.
 */
public final class ViewRingSliders {
    private ViewRingSliders() {
    }

    /** Sodium's video options (optional mod: matched by name, not by type). */
    private static final String SODIUM_OPTIONS = "net.caffeinemc.mods.sodium.client.gui.SodiumOptionsGUI";
    private static final String SODIUM_GUI = "net.caffeinemc.mods.sodium.client.gui.options.";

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

    /** Vanilla's video options with the outer and far rings after the view distance. */
    public static OptionInstance<?>[] withRings(OptionInstance<?>[] options, Options gameOptions) {
        List<OptionInstance<?>> list = new ArrayList<>(List.of(options));
        int at = list.indexOf(gameOptions.renderDistance());
        list.addAll(at < 0 ? list.size() : at + 1, List.of(
                vanillaRing("maxy.view_ring.outer", ViewRingSettings.outer(), ViewRingSettings::setOuter),
                vanillaRing("maxy.view_ring.far", ViewRingSettings.far(), ViewRingSettings::setFar)));
        return list.toArray(OptionInstance<?>[]::new);
    }

    private static OptionInstance<Integer> vanillaRing(String caption, int value, IntConsumer set) {
        return new OptionInstance<>(
                caption,
                OptionInstance.noTooltip(),
                (text, chunks) -> Options.genericValueLabel(text, Component.translatable("options.chunks", chunks)),
                new OptionInstance.IntRange(ViewRingSettings.min(), ViewRingSettings.max(), false),
                value,
                chunks -> {
                    set.accept(chunks);
                    Minecraft.getInstance().levelRenderer.needsUpdate();
                });
    }

    /**
     * Sodium's general page with the outer and far rings after its view distance option, built with
     * Sodium's own option classes (a slider in chunks, applied with its other options). On any
     * mismatch with the Sodium version the page stays as it was.
     */
    public static Object sodiumGeneralPage(Object page) {
        try {
            Class<?> pageClass = Class.forName(SODIUM_GUI + "OptionPage");
            Class<?> groupClass = Class.forName(SODIUM_GUI + "OptionGroup");
            Class<?> optionClass = Class.forName(SODIUM_GUI + "Option");
            Method getGroups = pageClass.getMethod("getGroups");
            Method getName = pageClass.getMethod("getName");
            Method getOptions = groupClass.getMethod("getOptions");
            Method optionName = optionClass.getMethod("getName");
            Method createGroup = groupClass.getMethod("createBuilder");

            List<Object> groups = new ArrayList<>();
            boolean added = false;
            for (Object group : (List<?>) getGroups.invoke(page)) {
                Object builder = createGroup.invoke(null);
                Method add = builder.getClass().getMethod("add", optionClass);
                for (Object option : (List<?>) getOptions.invoke(group)) {
                    add.invoke(builder, option);
                    if (!added && isTranslation((Component) optionName.invoke(option), "options.renderDistance")) {
                        add.invoke(builder, sodiumRing("maxy.view_ring.outer", ViewRingSettings::outer, ViewRingSettings::setOuter));
                        add.invoke(builder, sodiumRing("maxy.view_ring.far", ViewRingSettings::far, ViewRingSettings::setFar));
                        added = true;
                    }
                }
                groups.add(builder.getClass().getMethod("build").invoke(builder));
            }
            if (!added) {
                return page;
            }
            Class<?> immutableList = Class.forName("com.google.common.collect.ImmutableList");
            Object groupList = immutableList.getMethod("copyOf", java.util.Collection.class).invoke(null, groups);
            return pageClass.getConstructor(Component.class, immutableList).newInstance(getName.invoke(page), groupList);
        } catch (ReflectiveOperationException | ClassCastException | LinkageError exception) {
            MaxYMod.LOGGER.warn("MaxY: could not add the view ring options to Sodium's video settings", exception);
            return page;
        }
    }

    private static boolean isTranslation(Component component, String key) {
        return component.getContents() instanceof TranslatableContents contents && key.equals(contents.getKey());
    }

    /** One ring as a Sodium slider option (2..32 chunks), stored in ViewRingSettings; applying sends the rings. */
    private static Object sodiumRing(String caption, IntSupplier get, IntConsumer set) throws ReflectiveOperationException {
        Class<?> storageClass = Class.forName(SODIUM_GUI + "storage.OptionStorage");
        Object storage = Proxy.newProxyInstance(ViewRingSliders.class.getClassLoader(), new Class<?>[] {storageClass},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getData" -> ViewRingSettings.class;
                    case "save" -> {
                        ViewRingSettings.sendToServer();
                        yield null;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "MaxY view rings";
                    default -> null;
                });

        Class<?> optionImpl = Class.forName(SODIUM_GUI + "OptionImpl");
        Class<?> optionClass = Class.forName(SODIUM_GUI + "Option");
        Class<?> formatterClass = Class.forName(SODIUM_GUI + "control.ControlValueFormatter");
        Class<?> sliderClass = Class.forName(SODIUM_GUI + "control.SliderControl");
        Object formatter = formatterClass.getMethod("translateVariable", String.class).invoke(null, "options.chunks");
        java.lang.reflect.Constructor<?> slider = sliderClass.getConstructor(
                optionClass, int.class, int.class, int.class, formatterClass);
        Function<Object, Object> control = option -> {
            try {
                return slider.newInstance(option, ViewRingSettings.min(), ViewRingSettings.max(), 1, formatter);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException(exception);
            }
        };
        BiConsumer<Object, Integer> setter = (data, chunks) -> set.accept(chunks);
        Function<Object, Integer> getter = data -> get.getAsInt();

        Object builder = optionImpl.getMethod("createBuilder", Class.class, storageClass).invoke(null, int.class, storage);
        Class<?> builderClass = builder.getClass();
        builderClass.getMethod("setName", Component.class).invoke(builder, Component.translatable(caption));
        builderClass.getMethod("setTooltip", Component.class).invoke(builder, Component.translatable(caption + ".tooltip"));
        builderClass.getMethod("setControl", Function.class).invoke(builder, control);
        builderClass.getMethod("setBinding", BiConsumer.class, Function.class).invoke(builder, setter, getter);
        Class<?> impact = Class.forName(SODIUM_GUI + "OptionImpact");
        builderClass.getMethod("setImpact", impact).invoke(builder, impact.getField("HIGH").get(null));
        Class<?> flag = Class.forName(SODIUM_GUI + "OptionFlag");
        Object flags = Array.newInstance(flag, 1);
        Array.set(flags, 0, flag.getField("REQUIRES_RENDERER_RELOAD").get(null));
        builderClass.getMethod("setFlags", flags.getClass()).invoke(builder, flags);
        return builderClass.getMethod("build").invoke(builder);
    }
}
