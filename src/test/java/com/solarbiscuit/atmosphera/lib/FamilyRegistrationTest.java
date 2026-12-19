package com.solarbiscuit.atmosphera.lib;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.mesh.BitField;
import com.solarbiscuit.atmosphera.lib.mesh.VertexBits;
import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.shader.ShaderSnippets;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registration smoke (T0): every {@code @Mod} class of the family constructs in the stand-in FML context with
 * dist = CLIENT, and the client-only registrations happen. Regression of 2026-12-12: {@code FMLEnvironment.dist} was
 * null in the offline dump, Gale (optional on both sides since 0.9.0) took the server path, and its foliage features,
 * vertex bits and snippets were missing from every checked program.
 */
class FamilyRegistrationTest {
    private static List<FamilyBoot.ModEntry> mods;

    @BeforeAll
    static void boot() {
        mods = FamilyBoot.boot();
    }

    @Test
    void everyModConstructsOnce() {
        List<String> ids = mods.stream().map(FamilyBoot.ModEntry::modId).sorted().toList();
        assertEquals(FamilyBoot.MOD_IDS.stream().sorted().toList(), ids, "@Mod classes found and constructed");
        assertEquals("atmospheralib", mods.get(0).modId(), "AtmospheraLib is constructed first, as Forge does");
    }

    @Test
    void distIsClient() {
        assertEquals(Dist.CLIENT, FMLEnvironment.dist, "the mods were constructed as on a client");
    }

    @Test
    void galeRegistersItsClientCode() {
        List<AtmosFeature> gale = FeatureRegistry.all().stream().filter(f -> f.ownerModId().equals("gale")).toList();
        assertFalse(gale.isEmpty(), "Gale registered no feature: its client code (GaleClient.init) did not run");
        assertTrue(gale.stream().anyMatch(f -> f.uses(AtmosFeature.Uses.TERRAIN_SHADER)),
                "Gale has no terrain-shader feature (the waving foliage): " + ids(gale));
        assertTrue(VertexBits.fields().stream().map(BitField::owner).anyMatch("gale"::equals),
                "Gale allocated no vertex bits (the waving class bits)");
        assertTrue(ShaderSnippets.featuresAt(com.solarbiscuit.atmosphera.lib.shader.ShaderHook.values()).stream()
                .anyMatch(f -> f.ownerModId().equals("gale")), "Gale registered no shader snippet");
        assertTrue(AtmosConfig.all().stream().anyMatch(c -> c.modId().equals("gale")), "Gale registered no client config");
    }

    @Test
    void everyFeatureModRegistersFeaturesAndAConfig() {
        Set<String> owners = FeatureRegistry.all().stream().map(AtmosFeature::ownerModId).collect(Collectors.toCollection(TreeSet::new));
        Set<String> configs = AtmosConfig.all().stream().map(AtmosConfig::modId).collect(Collectors.toCollection(TreeSet::new));
        for (String mod : FamilyBoot.MOD_IDS) {
            assertTrue(owners.contains(mod), mod + " registered no feature (owners: " + owners + ")");
            assertTrue(configs.contains(mod), mod + " registered no client config (configs: " + configs + ")");
        }
    }

    private static String ids(List<AtmosFeature> features) {
        return features.stream().map(AtmosFeature::id).collect(Collectors.joining(", "));
    }
}
