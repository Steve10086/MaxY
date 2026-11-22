package com.maxy.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import com.maxy.MaxYMod;
import com.maxy.network.ViewRingsPayload;
import com.maxy.section.ViewRings;

import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The outer and far ring radii (chunks), set in the video settings next to the inner ring. The inner
 * ring is the vanilla view distance slider. The effective view distance is the largest of the three:
 * the client asks the server for it, the integrated server follows it, and the client renders to it.
 */
public final class ViewRingSettings {
    private static final Path FILE = FMLPaths.CONFIGDIR.get().resolve(MaxYMod.MODID + "-view-rings.properties");
    private static final int MIN = 2;
    private static final int MAX = 32;
    private static int outer = ViewRings.DEFAULT_OUTER;
    private static int far = ViewRings.DEFAULT_FAR;

    static {
        load();
    }

    private ViewRingSettings() {
    }

    public static int outer() {
        return outer;
    }

    public static int far() {
        return far;
    }

    public static void setOuter(int chunks) {
        outer = clamp(chunks);
        save();
    }

    public static void setFar(int chunks) {
        far = clamp(chunks);
        save();
    }

    public static int min() {
        return MIN;
    }

    public static int max() {
        return MAX;
    }

    /** The view distance in chunks: the largest of the inner ring (the vanilla slider) and the two settings. */
    public static int effective(int inner) {
        return Math.max(inner, Math.max(outer, far));
    }

    /** Sends the three rings to the server when it takes the payload (a server without MaxY keeps the defaults). */
    public static void sendToServer() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null || !minecraft.getConnection().hasChannel(ViewRingsPayload.TYPE)) {
            return;
        }
        int inner = minecraft.options.renderDistance().get();
        PacketDistributor.sendToServer(new ViewRingsPayload(inner, outer, far));
    }

    private static int clamp(int chunks) {
        return Math.max(MIN, Math.min(MAX, chunks));
    }

    private static void load() {
        Properties properties = new Properties();
        try {
            if (Files.exists(FILE)) {
                try (InputStream input = Files.newInputStream(FILE)) {
                    properties.load(input);
                }
            }
            outer = clamp(Integer.parseInt(properties.getProperty("outer", String.valueOf(ViewRings.DEFAULT_OUTER))));
            far = clamp(Integer.parseInt(properties.getProperty("far", String.valueOf(ViewRings.DEFAULT_FAR))));
        } catch (IOException | NumberFormatException exception) {
            MaxYMod.LOGGER.warn("MaxY: could not read {}, using the default ring radii", FILE, exception);
        }
    }

    private static void save() {
        Properties properties = new Properties();
        properties.setProperty("outer", String.valueOf(outer));
        properties.setProperty("far", String.valueOf(far));
        try {
            Files.createDirectories(FILE.getParent());
            try (OutputStream output = Files.newOutputStream(FILE)) {
                properties.store(output, "MaxY view rings in chunks: outer and far (the inner ring is the view distance)");
            }
        } catch (IOException exception) {
            MaxYMod.LOGGER.warn("MaxY: could not save {}", FILE, exception);
        }
    }
}
