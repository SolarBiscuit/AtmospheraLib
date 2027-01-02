package com.solarbiscuit.atmosphera.lib.mesh;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spare vertex bits as the whole family allocates them: no two fields share a physical bit (the 5 material bits,
 * the 16 light bits, spilled material fields in light bits), the totals fit, and each generated GLSL macro reads
 * exactly its own field under a name no other field has.
 */
class VertexBitsTest {
    private static final Pattern DEFINE = Pattern.compile(
            "#define (\\w+)\\(bits\\) \\(\\(\\((bits|ATMOS_SPILL_BITS)\\) >> (\\d+)u\\) & (\\d+)u\\)");

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void noTwoFieldsShareABit() {
        List<String> problems = overlaps(VertexBits.fields());
        assertTrue(problems.isEmpty(), String.join("\n", problems) + "\nfields: " + VertexBits.fields());
    }

    @Test
    void totalsFit() {
        int material = 0, light = 0;
        for (BitField f : VertexBits.fields()) {
            if (f.kind() == BitField.Kind.LIGHT || f.spilled()) {
                light += f.width();
            } else {
                material += f.width();
            }
        }
        assertTrue(material <= VertexBits.MATERIAL_BITS, material + " material bits used of " + VertexBits.MATERIAL_BITS);
        assertTrue(light <= VertexBits.LIGHT_BITS, light + " light bits used of " + VertexBits.LIGHT_BITS);
        assertTrue(VertexBits.MATERIAL_SHIFT + VertexBits.MATERIAL_BITS <= 8, "material bits run past Xenon's byte");
    }

    @Test
    void macrosAreUniqueAndReadTheirOwnField() {
        Map<String, BitField> byMacro = new HashMap<>();
        for (BitField f : VertexBits.fields()) {
            BitField other = byMacro.put(f.glslMacro(), f);
            assertNull(other, "two fields share the macro " + f.glslMacro() + ": " + other + " and " + f);
        }
        String defines = VertexBits.glslDefines();
        Matcher m = DEFINE.matcher(defines);
        int count = 0;
        while (m.find()) {
            count++;
            BitField f = byMacro.get(m.group(1));
            assertTrue(f != null, "define for an unknown field: " + m.group());
            assertEquals(f.spilled() ? "ATMOS_SPILL_BITS" : "bits", m.group(2), f + ": source word");
            assertEquals(f.spilled() ? f.lightOffset() : f.offset(), Integer.parseInt(m.group(3)), f + ": shift");
            assertEquals((1 << f.width()) - 1, Integer.parseInt(m.group(4)), f + ": mask");
        }
        assertEquals(VertexBits.fields().size(), count, "one #define per field:\n" + defines);
    }

    @Test
    void packLightKeepsVanillaLight() {
        assertEquals(0xAB00CD00, VertexBits.packLight(0, 0xABCD) & 0xFF00FF00);
        assertEquals(0x00F000F0, VertexBits.packLight(0x00F000F0, 0xFFFF) & 0x00FF00FF);
    }

    @Test
    void oracleCatchesAnOverlap() {
        BitField a = new BitField(BitField.Kind.MATERIAL, "x", "a", 0, 3);
        BitField b = new BitField(BitField.Kind.MATERIAL, "y", "b", 2, 2);
        BitField c = new BitField(BitField.Kind.LIGHT, "x", "c", 4, 4);
        BitField d = new BitField(BitField.Kind.MATERIAL, "y", "d", 5, 2, 6); // spilled into light bits 6..7
        assertEquals(2, overlaps(List.of(a, b, c, d)).size(), String.join("\n", overlaps(List.of(a, b, c, d))));
        assertTrue(overlaps(List.of(a, c)).isEmpty());
        assertThrows(IllegalStateException.class, () -> VertexBits.light("test", "late", 1), "allocation after freeze");
    }

    /** 0.24.7: the same bits and the same lines whichever mod was built first; fields that no longer fit go to the light bits. */
    @Test
    void placesDoNotDependOnWhoWasFirst() {
        String[] expected = null;
        for (int swap = 0; swap < 2; swap++) {
            BitField a = new BitField(BitField.Kind.MATERIAL, "a", "one", swap * 2, 2);
            BitField b = new BitField(BitField.Kind.MATERIAL, "b", "two", 4 - swap * 4, 2);
            BitField c = new BitField(BitField.Kind.LIGHT, "b", "lamp", swap * 7, 4);
            BitField d = new BitField(BitField.Kind.MATERIAL, "c", "three", 9 + swap, 2);
            assertTrue(VertexBits.place(List.of(a, b, c, d)));
            assertTrue(overlaps(List.of(a, b, c, d)).isEmpty(), () -> String.join("\n", overlaps(List.of(a, b, c, d))));
            assertTrue(d.spilled() && d.lightOffset() == 4 && !a.spilled() && !b.spilled(), "only the last spills: " + d);
            String[] now = {a.toString(), b.toString(), c.toString(), d.toString(), a.glslDefine(), d.glslDefine()};
            if (expected != null) {
                org.junit.jupiter.api.Assertions.assertArrayEquals(expected, now);
            }
            expected = now;
        }
        BitField wide = new BitField(BitField.Kind.LIGHT, "a", "wide", 3, 12);
        assertEquals(false, VertexBits.place(List.of(wide, new BitField(BitField.Kind.LIGHT, "b", "more", 0, 5))), "17 bits do not fit");
        assertEquals(3, wide.offset(), "nothing moved");
    }

    /** One line per bit claimed twice, in the material bits or in the light bits. */
    static List<String> overlaps(List<BitField> fields) {
        BitField[] material = new BitField[32];
        BitField[] light = new BitField[32];
        List<String> problems = new java.util.ArrayList<>();
        for (BitField f : fields) {
            boolean inLight = f.kind() == BitField.Kind.LIGHT || f.spilled();
            int start = f.spilled() ? f.lightOffset() : f.offset();
            int limit = inLight ? VertexBits.LIGHT_BITS : VertexBits.MATERIAL_BITS;
            if (f.width() < 1 || start < 0 || start + f.width() > limit) {
                problems.add(f + " lies outside its " + limit + " bits");
                continue;
            }
            claim(inLight ? light : material, inLight ? "light" : "material", start, f, problems);
            if (f.spilled()) {
                // Hooks still write a spilled field into their material word, above the real material bits, and
                // VertexBits.spillLight reads it from there: those positions must not overlap either.
                if (f.offset() < VertexBits.MATERIAL_BITS || f.offset() + f.width() > 32) {
                    problems.add(f + ": spilled field not above the material bits of its word");
                } else {
                    claim(material, "material word", f.offset(), f, problems);
                }
            }
        }
        return problems;
    }

    private static void claim(BitField[] space, String what, int start, BitField f, List<String> problems) {
        for (int bit = start; bit < start + f.width(); bit++) {
            if (space[bit] != null) {
                problems.add(what + " bit " + bit + ": " + space[bit] + " and " + f);
                return;
            }
            space[bit] = f;
        }
    }
}
