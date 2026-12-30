package com.solarbiscuit.atmosphera.atmosphera.sky;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Atmosphera 0.25.14 (AR-26): leaving a world frees pictures, not what was read from the resource packs. No GL: nothing is loaded. */
class SkyFilesTest {
    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @AfterEach
    void none() {
        NebulaImages.packsRead(List.of());
        NightSky.packsRead(new NightSky.Meta[8]);
        SkyPass.packMoonRead(1f);
    }

    private static Object field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    @Test
    void whatWasReadOutlivesTheWorld() throws Exception {
        List<ResourceLocation> list = List.of(new ResourceLocation("atmosphera", "textures/nebula/01_lagoon.jpg"));
        NightSky.Meta[] nights = new NightSky.Meta[8];
        nights[2] = new NightSky.Meta("amethyst", list.get(0), 90f, new float[3], 1f, true, 1f, true);
        new SkyFiles().apply(new SkyFiles.Read(list, nights, 1.25f), null, null);
        boolean[] failed = (boolean[]) field(NightSky.class, "FAILED");
        failed[2] = true;
        SkyPass.release();
        assertEquals(list, NebulaImages.list());
        assertEquals("lagoon", NebulaImages.name(0));
        assertNotNull(((Object[]) field(NightSky.class, "META"))[2]);
        assertEquals(1.25f, field(SkyPass.class, "packDisc"));
        assertFalse(failed[2], "a photo that could not be read is tried again in the next world");
    }

    /** A pack that cannot be read must not end the whole resource reload. */
    @Test
    void aBrokenPackIsNoError() {
        SkyFiles.Read read = new SkyFiles().prepare(ResourceManager.Empty.INSTANCE, null);
        assertEquals(List.of(), read.nebulas());
        assertEquals(8, Arrays.stream(read.nights()).filter(m -> m == null).count());
        assertEquals(1f, read.moonDisc());
    }
}
