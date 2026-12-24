package com.solarbiscuit.atmosphera.lib.compat.voxy;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import com.solarbiscuit.atmosphera.lib.world.LodTerrain;
import me.cortex.voxy.client.api.ext.LodShaderExtension;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.20.0: the lib against NeoVoxy's extension API versions, without NeoVoxy. */
class NeoVoxyApiTest {
    private static final List<String> CALLS = new ArrayList<>();

    public static class Api5 {
        public static void requestRendererRebuild(String reason) {
            CALLS.add("rebuild " + reason);
        }
    }

    public static class Api6 extends Api5 {
        public static void requestSectionRemesh(String reason) {
            CALLS.add("remesh " + reason);
        }
    }

    public static class Api7 extends Api6 {
        public static void requestSectionReport(String reason) {
            CALLS.add("report " + reason);
        }
    }

    public static class Api7Broken extends Api6 {
        public static void requestSectionReport(String reason) {
            throw new IllegalStateException("broken");
        }
    }

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @BeforeEach
    void reset() {
        CALLS.clear();
    }

    @Test
    void sectionsAreAskedTheCheapestWayThereIs() {
        assertEquals("requestSectionReport", NativeVoxyBackend.askSections(Api7.class, "a"));
        assertEquals("requestSectionRemesh", NativeVoxyBackend.askSections(Api6.class, "b"));
        assertEquals("requestRendererRebuild", NativeVoxyBackend.askSections(Api5.class, "c"));
        assertNull(NativeVoxyBackend.askSections(Object.class, "d"));
        assertEquals(List.of("report a", "remesh b", "rebuild c"), CALLS, "one call each");
    }

    @Test
    void aFailingRequestFallsBackToTheNext() {
        assertEquals("requestSectionRemesh", NativeVoxyBackend.askSections(Api7Broken.class, "a"));
        assertEquals(List.of("remesh a"), CALLS);
    }

    @Test
    void theExtensionsAnswerAsBefore() {
        LodShaderExtension full = (LodShaderExtension) NeoVoxyExtensions.full();
        LodShaderExtension materials = (LodShaderExtension) NeoVoxyExtensions.materials();
        assertEquals("atmosphera", full.id());
        assertEquals("atmosphera-materials", materials.id());
        assertEquals(7, full.targetApi());
        assertEquals(7, materials.targetApi());
        assertEquals("", materials.glslCommon() + materials.glslVertex() + materials.glslFragment() + materials.glslFog());
        assertEquals(0, materials.requires());
    }

    @Test
    void columnsGoOnlyToAHandlerThatWantsThem() {
        boolean[] wanted = {false};
        int[] got = {0};
        VoxyBridge.setLodColumns(new VoxyBridge.LodColumns() {
            @Override
            public void sectionColumns(int lodLevel, int x, int y, int z, short[] top, short[] water) {
                got[0]++;
            }

            @Override
            public boolean wanted() {
                return wanted[0];
            }
        });
        try {
            LodShaderExtension full = (LodShaderExtension) NeoVoxyExtensions.full();
            full.sectionColumns(0, 0, 0, 0, new short[1024], new short[1024]);
            assertEquals(0, got[0]);
            wanted[0] = true;
            full.sectionColumns(0, 0, 0, 0, new short[1024], new short[1024]);
            assertEquals(1, got[0]);
        } finally {
            VoxyBridge.setLodColumns(null);
        }
    }

    @Test
    void aClosedWorldEndsTheTerrainEpoch() {
        int before = LodTerrain.epoch();
        ((LodShaderExtension) NeoVoxyExtensions.full()).onWorldClosed();
        assertTrue(LodTerrain.epoch() != before);
    }
}
