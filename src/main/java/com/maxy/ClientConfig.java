package com.maxy;

import net.neoforged.neoforge.common.ModConfigSpec;

/** MaxY's client settings (config/maxy-client.toml; Mods > MaxY > Config). */
public final class ClientConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    /** How the background (sky and fog) looks inside World 2's abysses. */
    public enum AbyssBackground {
        /** The surface's sky and fog: the abyss is open to the sky. */
        SURFACE,
        /** Like any cave below y 64: the sky and fog go black. */
        CAVE
    }

    public static final ModConfigSpec.EnumValue<AbyssBackground> ABYSS_BACKGROUND = BUILDER
            .comment("Background (sky and fog) inside World 2's abysses: SURFACE shows the surface's sky, "
                    + "CAVE darkens it like any cave below y 64.")
            .defineEnum("abyssBackground", AbyssBackground.SURFACE);

    public static final ModConfigSpec.BooleanValue OUTER_FOG = BUILDER
            .comment("MaxY's outer fog: terrain fog closing in on the edge of what has loaded (generation fronts). Off while Distant Horizons is installed.")
            .define("outerFog", true);

    public static final ModConfigSpec.BooleanValue GAP_FOG = BUILDER
            .comment("MaxY's block fog: fog at the missing sections the camera can see through.")
            .define("gapFog", true);

    static final ModConfigSpec SPEC = BUILDER.build();

    private ClientConfig() {
    }
}
