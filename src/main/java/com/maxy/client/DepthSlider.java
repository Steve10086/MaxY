package com.maxy.client;

import java.util.function.IntConsumer;

import com.maxy.world.DeepWorlds;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

/**
 * The create-world screen's depth slider: step 0 is vanilla's world (bottom -64), step n (1..6) is the n-th of {@link DeepWorlds#DEPTHS}.
 * Moving it hands the new step to the screen, which swaps the overworld for the deep world.
 */
public final class DepthSlider extends AbstractSliderButton {
    private final IntConsumer onStep;
    private int step;

    public DepthSlider(int width, int step, IntConsumer onStep) {
        super(0, 0, width, 20, Component.empty(), stepToValue(step));
        this.step = step;
        this.onStep = onStep;
        this.updateMessage();
    }

    /** Sets the slider to {@code next} as a drag would (dev probe). */
    public void select(int next) {
        this.value = stepToValue(next);
        this.applyValue();
    }

    /** The slider of the create-world screen that is open (dev probe), or null. */
    public static volatile DepthSlider current;

    public int step() {
        return this.step;
    }

    private static double stepToValue(int step) {
        return step / (double) DeepWorlds.DEPTHS.length;
    }

    public static Component describe(int step) {
        Component value = step == 0
                ? Component.translatable("maxy.createWorld.depth.vanilla")
                : Component.literal("-" + String.format("%,d", DeepWorlds.DEPTHS[step - 1]));
        return Component.translatable("maxy.createWorld.depth", value);
    }

    @Override
    protected void updateMessage() {
        this.setMessage(describe(this.step));
    }

    @Override
    protected void applyValue() {
        int next = (int) Math.round(this.value * DeepWorlds.DEPTHS.length);
        // Snap to the step the handle is nearest to.
        this.value = stepToValue(next);
        if (next != this.step) {
            this.step = next;
            this.onStep.accept(next);
        }
        this.updateMessage();
    }
}
