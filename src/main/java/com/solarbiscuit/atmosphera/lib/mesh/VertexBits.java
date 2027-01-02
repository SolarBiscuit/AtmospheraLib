package com.solarbiscuit.atmosphera.lib.mesh;

import java.util.ArrayList;
import java.util.List;

/**
 * Hands out the spare bits of Xenon's compact chunk vertex, so the Atmosphera mods never collide.
 * <ul>
 *   <li>{@link BitField.Kind#MATERIAL}: material byte bits 3-7 (Sodium uses 0-2). 5 bits, per quad.</li>
 *   <li>{@link BitField.Kind#LIGHT}: the high byte of the block-light and of the sky-light u16. 16 bits, per vertex.
 *       Logical bits 0-7 sit in the block-light high byte, 8-15 in the sky-light high byte.</li>
 * </ul>
 * Allocate during mod construction. Allocation fails loudly when the bits run out.
 */
public final class VertexBits {
    public static final int MATERIAL_BITS = 5;
    public static final int LIGHT_BITS = 16;
    /** Sodium's own material bits; Atmosphera's start above them. */
    public static final int MATERIAL_SHIFT = 3;

    private static final List<BitField> FIELDS = new ArrayList<>();
    private static int materialUsed;
    private static int lightUsed;
    private static boolean frozen;
    /** 0.17.3 (LB-10): material fields kept in light bits, in allocation order; an array once frozen. */
    private static final List<BitField> SPILLED = new ArrayList<>();
    private static volatile BitField[] spilled = new BitField[0]; // 0.17.9 (WMS-002): read by mesh workers
    private static int spillUsed;
    /** The real material bits of a material word (the rest are spilled fields). */
    public static final int MATERIAL_MASK = (1 << MATERIAL_BITS) - 1;

    private VertexBits() {
    }

    public static synchronized BitField material(String owner, String name, int width) {
        return allocate(BitField.Kind.MATERIAL, owner, name, width);
    }

    public static synchronized BitField light(String owner, String name, int width) {
        return allocate(BitField.Kind.LIGHT, owner, name, width);
    }

    private static BitField allocate(BitField.Kind kind, String owner, String name, int width) {
        if (frozen) {
            throw new IllegalStateException("Atmosphera vertex bits must be allocated during mod construction");
        }
        // 0.18.0 (WMS-013): two fields behind one macro would read each other's bits
        String macro = new BitField(kind, java.util.Objects.requireNonNull(owner, "owner"),
                java.util.Objects.requireNonNull(name, "name"), 0, 1).glslMacro();
        for (BitField field : FIELDS) {
            if (field.glslMacro().equals(macro)) {
                throw new IllegalArgumentException("Vertex bits " + owner + ":" + name + " read through " + macro
                        + ", like " + field);
            }
        }
        if (kind == BitField.Kind.MATERIAL && width >= 1 && materialUsed + width > MATERIAL_BITS
                && lightUsed + width <= LIGHT_BITS) {
            // 0.17.3 (LB-10): the material bits are full; the field takes free light bits behind the same macro.
            BitField field = new BitField(kind, owner, name, MATERIAL_BITS + spillUsed, width, lightUsed);
            spillUsed += width;
            lightUsed += width;
            FIELDS.add(field);
            SPILLED.add(field);
            return field;
        }
        int used = kind == BitField.Kind.MATERIAL ? materialUsed : lightUsed;
        int limit = kind == BitField.Kind.MATERIAL ? MATERIAL_BITS : LIGHT_BITS;
        if (width < 1 || used + width > limit) {
            throw new IllegalStateException("Out of Atmosphera " + kind + " vertex bits: " + owner + ":" + name
                    + " wants " + width + ", " + (limit - used) + " left. Allocated: " + FIELDS);
        }
        BitField field = new BitField(kind, owner, name, used, width);
        if (kind == BitField.Kind.MATERIAL) {
            materialUsed += width;
        } else {
            lightUsed += width;
        }
        FIELDS.add(field);
        return field;
    }

    public static synchronized void freeze() {
        if (!frozen) {
            frozen = true;
            // the library's developer fields last, so that they are the ones that no longer fit
            List<BitField> fixed = com.solarbiscuit.atmosphera.lib.util.LoadOrder.fixed(FIELDS, 0,
                    f -> f.owner().equals(com.solarbiscuit.atmosphera.lib.AtmospheraLib.MOD_ID) ? "~" : f.owner());
            if (place(fixed)) {
                FIELDS.clear();
                FIELDS.addAll(fixed);
                SPILLED.clear();
                for (BitField field : fixed) {
                    if (field.spilled()) {
                        SPILLED.add(field);
                    }
                }
            }
            for (BitField field : SPILLED) {
                com.solarbiscuit.atmosphera.lib.AtmospheraLib.LOGGER.info("Material bits full: {}:{} uses light bits {}..{}.",
                        field.owner(), field.name(), field.lightOffset(), field.lightOffset() + field.width() - 1);
            }
        }
        spilled = SPILLED.toArray(new BitField[0]);
    }

    /**
     * 0.24.7 (LB-24): hands out the bits again, in this order and by the rules of {@link #allocate}. The bit numbers are part of
     * the shader text. False when they don't fit this way (fields of several bits can leave a gap): nothing is changed then.
     */
    static boolean place(List<BitField> fields) {
        int[][] places = new int[fields.size()][];
        int material = 0, light = 0, spill = 0;
        for (int i = 0; i < places.length; i++) {
            BitField field = fields.get(i);
            int width = field.width();
            if (field.kind() == BitField.Kind.LIGHT) {
                places[i] = new int[] {light, -1};
                light += width;
            } else if (material + width <= MATERIAL_BITS) {
                places[i] = new int[] {material, -1};
                material += width;
            } else {
                places[i] = new int[] {MATERIAL_BITS + spill, light};
                spill += width;
                light += width;
            }
        }
        if (light > LIGHT_BITS) {
            return false;
        }
        for (int i = 0; i < places.length; i++) {
            fields.get(i).place(places[i][0], places[i][1]);
        }
        return true;
    }

    public static synchronized List<BitField> fields() {
        return List.copyOf(FIELDS);
    }

    /** {@code #define} lines for every field, for the generated shader header. */
    public static synchronized String glslDefines() {
        StringBuilder out = new StringBuilder();
        for (BitField field : FIELDS) {
            out.append(field.glslDefine());
        }
        return out.toString();
    }

    /** 0.17.3 (LB-10): the light bits of the spilled fields set in a material word (0 when there are none). */
    public static int spillLight(int material) {
        BitField[] fields = spilled;
        if (fields.length == 0 || material >>> MATERIAL_BITS == 0) {
            return 0;
        }
        int light = 0;
        for (BitField field : fields) {
            light |= field.get(material) << field.lightOffset();
        }
        return light;
    }

    /** Whether a mod owns a spilled field (its mesh features then need what light bits need). */
    public static synchronized boolean spillsFor(String owner) {
        for (BitField field : SPILLED) {
            if (field.owner().equals(owner)) {
                return true;
            }
        }
        return false;
    }

    /** Packs 16 logical light bits into the spare bytes of a Sodium vertex light value. */
    public static int packLight(int light, int bits) {
        return (light & 0x00FF00FF) | ((bits & 0xFF) << 8) | (((bits >>> 8) & 0xFF) << 24);
    }
}
