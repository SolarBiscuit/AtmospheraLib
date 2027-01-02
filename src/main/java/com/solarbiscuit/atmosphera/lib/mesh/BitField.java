package com.solarbiscuit.atmosphera.lib.mesh;

import java.util.Locale;

/**
 * A named range of Atmosphera vertex bits, handed out by {@link VertexBits}.
 * Material fields live in the 5 spare material bits (values 0-31 overall); light fields live in the 16 spare
 * light-coordinate bits. Use {@link #set} on the CPU side and the {@link #glslMacro()} in shaders.
 */
public final class BitField {
    public enum Kind { MATERIAL, LIGHT }

    private final Kind kind;
    private final String owner;
    private final String name;
    /** Final from {@link VertexBits#freeze} on (0.24.7): before, in the order in which the mods were built. */
    private int offset;
    private final int width;
    private final int mask;
    /** 0.17.3 (LB-10): where a spilled material field sits in the light bits; -1 for every other field. */
    private int lightOffset;

    BitField(Kind kind, String owner, String name, int offset, int width) {
        this(kind, owner, name, offset, width, -1);
    }

    BitField(Kind kind, String owner, String name, int offset, int width, int lightOffset) {
        this.lightOffset = lightOffset;
        this.kind = kind;
        this.owner = owner;
        this.name = name;
        this.offset = offset;
        this.width = width;
        this.mask = (1 << width) - 1;
    }

    /** 0.24.7: its place for good, from {@link VertexBits#freeze}. */
    void place(int offset, int lightOffset) {
        this.offset = offset;
        this.lightOffset = lightOffset;
    }

    public Kind kind() {
        return kind;
    }

    public String owner() {
        return owner;
    }

    public String name() {
        return name;
    }

    /** Known after the freeze (client setup): don't keep it from mod construction. */
    public int offset() {
        return offset;
    }

    public int width() {
        return width;
    }

    /**
     * 0.17.3 (LB-10): a material field that did not fit in the 5 material bits and lives in free light bits. Hooks
     * still {@link #set} it in their material bits (above bit 4) and shaders still read it through {@link #glslMacro()};
     * the lib moves it. Per vertex instead of per quad, and 0 on LOD terrain.
     */
    public boolean spilled() {
        return lightOffset >= 0;
    }

    public int lightOffset() {
        return lightOffset;
    }

    /** Writes {@code value} into this field of {@code bits}. */
    public int set(int bits, int value) {
        return (bits & ~(mask << offset)) | ((value & mask) << offset);
    }

    public int get(int bits) {
        return (bits >>> offset) & mask;
    }

    /**
     * GLSL macro reading this field, for example {@code ATMOS_MAT_GALE_WAVE(atmos_MaterialBits)}.
     * Material fields read {@code atmos_MaterialBits} / {@code v_AtmosMaterialBits}, light fields read
     * {@code atmos_LightBits} / {@code v_AtmosLightBits}.
     */
    public String glslMacro() {
        return (kind == Kind.MATERIAL ? "ATMOS_MAT_" : "ATMOS_LIGHT_")
                + (owner + "_" + name).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
    }

    String glslDefine() {
        if (spilled()) {
            // The argument (atmos_MaterialBits or v_AtmosMaterialBits) is not used: ATMOS_SPILL_BITS is the light bits
            // of the same stage, defined by ShaderPatcher.
            return "#define " + glslMacro() + "(bits) (((ATMOS_SPILL_BITS) >> " + lightOffset + "u) & " + mask + "u)\n";
        }
        return "#define " + glslMacro() + "(bits) (((bits) >> " + offset + "u) & " + mask + "u)\n";
    }

    @Override
    public String toString() {
        return kind.name().toLowerCase(Locale.ROOT) + " " + owner + ":" + name + " [" + offset + ".." + (offset + width - 1) + "]"
                + (spilled() ? " in light bits [" + lightOffset + ".." + (lightOffset + width - 1) + "]" : "");
    }
}
