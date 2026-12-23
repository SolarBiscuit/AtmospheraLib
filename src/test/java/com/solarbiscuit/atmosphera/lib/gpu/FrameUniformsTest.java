package com.solarbiscuit.atmosphera.lib.gpu;

import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The AtmosFrame std140 block as the whole family registers it. {@code FrameUniforms.update} uploads slot i at byte
 * {@code 16 * i} (4 floats per slot, {@code rewrite} writes at {@code i * 16}), so the GLSL declaration must put member i
 * exactly there under std140 rules, and the block must fit the smallest {@code GL_MAX_UNIFORM_BLOCK_SIZE} GL allows.
 */
class FrameUniformsTest {
    /** GL 3.1+ guarantees at least this many bytes per uniform block. */
    static final int GL_MIN_MAX_UNIFORM_BLOCK_SIZE = 16384;

    private static final Pattern OPEN = Pattern.compile("^layout\\(std140[^)]*\\)\\s+uniform\\s+AtmosFrame\\s*\\{$");
    private static final Pattern MEMBER = Pattern.compile("^\\s*(\\w+)\\s+(\\w+)\\s*;\\s*(?://.*)?$");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** One parsed member and its std140 byte offset. */
    record Member(String type, String name, int offset) {
    }

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void membersSitWhereUpdateWritesThem() {
        String block = FrameUniforms.glslBlock();
        List<Member> members = parse(block);
        assertEquals(FrameUniforms.slotCount(), members.size(), "members declared vs slots registered");
        for (int i = 0; i < members.size(); i++) {
            Member m = members.get(i);
            assertEquals("vec4", m.type(), m.name() + ": update() writes 4 floats per slot");
            assertEquals(16 * i, m.offset(), m.name() + " (slot " + i + "): std140 offset vs the byte update() writes");
        }
    }

    /** 0.19.0: within a frame a slot is sent only when its value changed, and only that slot's. */
    @Test
    void onlyAChangedSlotIsSent() {
        float[] sent = new float[12];
        assertFalse(FrameUniforms.take(sent, 1, new float[4]), "zeros are there already");
        assertTrue(FrameUniforms.take(sent, 1, new float[] {1f, 2f, 3f, 4f}));
        assertFalse(FrameUniforms.take(sent, 1, new float[] {1f, 2f, 3f, 4f}));
        assertTrue(FrameUniforms.take(sent, 1, new float[] {1f, 2f, 3f, 5f}));
        assertTrue(FrameUniforms.take(sent, 2, new float[] {Float.NaN, 0f, 0f, 0f}));
        assertFalse(FrameUniforms.take(sent, 2, new float[] {Float.NaN, 0f, 0f, 0f}), "a NaN would be sent in every pass");
        org.junit.jupiter.api.Assertions.assertArrayEquals(new float[] {0f, 0f, 0f, 0f, 1f, 2f, 3f, 5f, Float.NaN, 0f, 0f, 0f}, sent);
    }

    /** 0.19.2 (CN-LIB-1): the part of the day stays 0 to 1 when the day time is below 0. */
    @Test
    void theDayFractionIsNeverNegative() {
        assertEquals(0.25f, FrameUniforms.dayFraction(6000));
        assertEquals(0.25f, FrameUniforms.dayFraction(6000 - 24000L * 5));
        assertEquals(0f, FrameUniforms.dayFraction(-24000));
        assertEquals(0.75f, FrameUniforms.dayFraction(-6000));
        assertEquals(0.5f, FrameUniforms.dayFraction(24000L * 3_000_000_000L + 12000));
    }

    @Test
    void aSlotIsFoundByName() {
        assertTrue(FrameUniforms.hasSlot("torrente_Absorb"), "Lumis asks for it");
        assertFalse(FrameUniforms.hasSlot("torrente_Abs"));
    }

    @Test
    void blockFitsEveryDriver() {
        List<Member> members = parse(FrameUniforms.glslBlock());
        assertTrue(FrameUniforms.slotCount() <= FrameUniforms.MAX_SLOTS,
                FrameUniforms.slotCount() + " slots, MAX_SLOTS " + FrameUniforms.MAX_SLOTS);
        int size = std140Size(members);
        assertTrue(size <= GL_MIN_MAX_UNIFORM_BLOCK_SIZE, "AtmosFrame is " + size + " bytes; GL guarantees only "
                + GL_MIN_MAX_UNIFORM_BLOCK_SIZE);
        assertEquals(FrameUniforms.slotCount() * 16, size, "block size vs the buffer update() allocates (slots * 16)");
    }

    @Test
    void namesAreUniqueLegalGlsl() {
        Set<String> seen = new HashSet<>();
        for (Member m : parse(FrameUniforms.glslBlock())) {
            assertTrue(seen.add(m.name()), "duplicate AtmosFrame member " + m.name());
            assertTrue(IDENT.matcher(m.name()).matches(), "not a GLSL identifier: " + m.name());
            assertFalse(m.name().startsWith("gl_"), "gl_ names are reserved: " + m.name());
            assertFalse(m.name().contains("__"), "names with __ are reserved in GLSL: " + m.name());
        }
        assertTrue(seen.contains("atmos_Time") && seen.contains("atmos_CameraPos"), "the lib's own slots come first");
    }

    @Test
    void parserCatchesABrokenBlock() {
        // The oracle itself: a vec3 member shifts nothing in std140 (16-byte alignment) but update() writes 4 floats,
        // and a newline in a slot comment puts text outside the comment.
        String block = FrameUniforms.glslBlock();
        List<Member> vec3 = parse(block.replaceFirst("vec4 atmos_CameraPos", "vec3 atmos_CameraPos"));
        assertEquals("vec3", vec3.get(1).type());
        String broken = block.replaceFirst("(vec4 atmos_Time; //[^\n]*)", "$1\n oops");
        AssertionError e = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> parse(broken));
        assertTrue(e.getMessage().contains("oops"), e.getMessage());
        // vec2 then vec4: the vec4 is aligned to 16, not packed at 8.
        assertEquals(List.of(0, 16), parse("layout(std140) uniform AtmosFrame {\n    vec2 a;\n    vec4 b;\n};\n")
                .stream().map(Member::offset).toList());
    }

    /** The members of the AtmosFrame block in declaration order, with their std140 offsets. */
    static List<Member> parse(String glsl) {
        String[] lines = glsl.split("\n", -1);
        int i = 0;
        while (i < lines.length && !OPEN.matcher(lines[i].trim()).matches()) {
            i++;
        }
        assertTrue(i < lines.length, "no 'layout(std140) uniform AtmosFrame {' line in:\n" + glsl);
        List<Member> out = new ArrayList<>();
        int offset = 0;
        for (i++; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().equals("};")) {
                return out;
            }
            if (line.isBlank()) {
                continue;
            }
            Matcher m = MEMBER.matcher(line);
            assertTrue(m.matches(), "not a member declaration inside AtmosFrame: '" + line + "'");
            String type = m.group(1);
            offset = align(offset, alignment(type));
            out.add(new Member(type, m.group(2), offset));
            offset += size(type);
        }
        throw new AssertionError("AtmosFrame block not closed with '};'");
    }

    /** std140 block size: the end of the last member rounded up to a vec4 (16 bytes). */
    static int std140Size(List<Member> members) {
        if (members.isEmpty()) {
            return 0;
        }
        Member last = members.get(members.size() - 1);
        return align(last.offset() + size(last.type()), 16);
    }

    private static int align(int offset, int alignment) {
        return (offset + alignment - 1) / alignment * alignment;
    }

    /** std140 base alignment (OpenGL 4.6 core spec 7.6.2.2, rules 1-5) of the types a frame slot could use. */
    private static int alignment(String type) {
        return switch (type) {
            case "float", "int", "uint", "bool" -> 4;
            case "vec2", "ivec2", "uvec2", "bvec2" -> 8;
            case "vec3", "ivec3", "uvec3", "bvec3", "vec4", "ivec4", "uvec4", "bvec4", "mat4" -> 16;
            default -> throw new AssertionError("type without a std140 rule here: " + type);
        };
    }

    private static int size(String type) {
        return switch (type) {
            case "float", "int", "uint", "bool" -> 4;
            case "vec2", "ivec2", "uvec2", "bvec2" -> 8;
            case "vec3", "ivec3", "uvec3", "bvec3" -> 12;
            case "vec4", "ivec4", "uvec4", "bvec4" -> 16;
            case "mat4" -> 64;
            default -> throw new AssertionError("type without a std140 rule here: " + type);
        };
    }
}
