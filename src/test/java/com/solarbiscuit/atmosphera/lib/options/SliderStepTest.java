package com.solarbiscuit.atmosphera.lib.options;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.18.0 (MIXOPT-020): Sodium's slider throws unless its step divides its range, and that took every page away. */
class SliderStepTest {
    @Test
    void everySliderReachesItsMaximum() {
        FamilyBoot.boot();
        List<String> wrong = new ArrayList<>();
        int checked = 0;
        for (AtmosConfig config : AtmosConfig.all()) {
            for (AtmosOption<?> o : config.options()) {
                if (o.step > 0 && o.max > o.min) {
                    checked++;
                    if (OptionsPage.sliderStep(o.min, o.max, o.step) != o.step) {
                        wrong.add(config.modId() + " " + o.path() + ": " + o.min + " to " + o.max + " by " + o.step);
                    }
                }
            }
        }
        assertTrue(checked > 50, "only " + checked + " sliders found");
        assertTrue(wrong.isEmpty(), "steps that miss the maximum: " + wrong);
        assertEquals(1, OptionsPage.sliderStep(0, 10, 3));
        assertEquals(1, OptionsPage.sliderStep(0, 10, 0));
    }
}
