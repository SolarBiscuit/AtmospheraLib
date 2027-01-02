package com.solarbiscuit.atmosphera.lib.util;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.gpu.FrameUniforms;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.24.7 (LB-24): what the mods register ends up in one order, whichever of them Forge built first. */
class LoadOrderTest {
    /** Entries "mod:n" of three mods, mixed the way threads mix them: each mod's own stay in order. */
    private static List<String> mixed(Random random) {
        List<List<String>> mods = new ArrayList<>();
        for (String mod : new String[] {"torrente", "gale", "lumis"}) {
            List<String> own = new ArrayList<>();
            for (int i = 9; i > 0; i--) { // downwards, so that sorting by the whole text would show
                own.add(mod + ":" + i);
            }
            mods.add(own);
        }
        List<String> out = new ArrayList<>(List.of("z", "a"));
        while (!mods.isEmpty()) {
            List<String> own = mods.get(random.nextInt(mods.size()));
            out.add(own.remove(0));
            mods.remove(List.of());
        }
        return out;
    }

    @Test
    void anyMixGivesOneOrder() {
        List<String> first = LoadOrder.fixed(mixed(new Random(0)), 2, s -> s.split(":")[0]);
        assertEquals(List.of("z", "a", "gale:9", "gale:8"), first.subList(0, 4), "own first, then by mod, as each mod wrote them");
        for (int seed = 1; seed < 200; seed++) {
            assertEquals(first, LoadOrder.fixed(mixed(new Random(seed)), 2, s -> s.split(":")[0]));
        }
    }

    @Test
    void theFamilysShaderTextIsInThatOrder() {
        FamilyBoot.boot();
        List<String> names = new ArrayList<>();
        Matcher m = Pattern.compile("vec4 (\\w+);").matcher(FrameUniforms.glslBlock());
        while (m.find()) {
            names.add(m.group(1));
        }
        List<String> mods = names.stream().filter(n -> !n.startsWith("atmos_")).toList();
        assertTrue(mods.size() > 40, "the family's slots: " + mods.size());
        assertEquals(mods.stream().sorted().toList(), mods, "slots of the mods by name");
        assertTrue(names.subList(0, names.size() - mods.size()).stream().allMatch(n -> n.startsWith("atmos_")), "the library's first");
        List<String> owners = FeatureRegistry.all().stream().map(AtmosFeature::ownerModId).toList();
        assertEquals(owners.stream().sorted().toList(), owners, "features by mod");
    }
}
