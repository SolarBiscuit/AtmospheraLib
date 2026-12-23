package com.solarbiscuit.atmosphera.lib.options;

import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.Objects;

/**
 * One setting, declared once through {@link AtmosConfig}: it lives in the mod's TOML file and appears in the
 * Atmosphera pages of Video Settings. {@link #get()} is cheap (cached per frame and tick since 0.14.0) and thread-safe.
 *
 * @param <T> Boolean, Integer, Double (shown as a percentage slider), an enum, or a String colour ({@link #rgb()})
 */
public final class AtmosOption<T> {
    /** COLOR (0.6.5): a #RRGGBB string, set in the TOML only (Embeddium's pages have no text field). */
    /** LIST (0.8.3): a list of strings, set in the TOML only. */
    /** TEXT (0.15.0): a plain string, set in the TOML only. */
    enum Control { TOGGLE, SLIDER, PERCENT, CYCLE, COLOR, LIST, TEXT }

    final AtmosConfig owner;
    final String path;
    final String nameKey;
    final String name;
    final String tooltip;
    final ChangeTier tier;
    final Control control;
    final int min;
    final int max;
    final int step;
    final Class<?> enumClass;
    final ForgeConfigSpec.ConfigValue<T> value;
    /** TOML only (0.8.3): kept out of Video Settings; set by {@link AtmosConfig#fileOnly(boolean)}. */
    boolean fileOnly;
    private Object lastApplied;

    AtmosOption(AtmosConfig owner, String path, String name, String tooltip, ChangeTier tier, Control control,
                int min, int max, int step, Class<?> enumClass, ForgeConfigSpec.ConfigValue<T> value) {
        this.owner = owner;
        this.path = path;
        this.nameKey = "atmosphera.option." + owner.modId() + "." + path;
        this.name = name;
        this.tooltip = tooltip;
        this.tier = tier;
        this.control = control;
        this.min = min;
        this.max = max;
        this.step = step;
        this.enumClass = enumClass;
        this.value = value;
    }

    public T get() {
        // 0.14.0 (PF-LIB-17): Forge's own per-value cache is dropped somewhere in the test pack (the audit JFR showed
        // every read walking the night-config map: 1.8 % of render-thread samples). This cache holds the value until
        // the generation changes: every frame start and server tick, and on any set or reload, so an edit made past
        // the library (a config mod calling ConfigValue.set) shows within one frame or tick. No allocation while the
        // value stays the same.
        // 0.18.0 (MIXOPT-021): a server view follows the server's ticks, everything else the client's frames
        int gen = (owner.isServerView() ? SERVER_GENERATION : GENERATION).get();
        Cached<T> c = cached;
        if (c != null && c.gen == gen) {
            return c.value;
        }
        T v = value.get();
        if (c != null && Objects.equals(c.value, v)) {
            c.gen = gen;
            return c.value;
        }
        cached = new Cached<>(gen, v);
        return v;
    }

    /** Sets the value in memory; {@link AtmosConfig#saveAndApply()} writes the file and applies the change. */
    public void set(T newValue) {
        value.set(newValue);
        invalidateAll();
        owner.markDirty();
    }

    /**
     * Makes every option re-read its value on the next {@link #get()} (0.14.0). Called at each frame start and after a set
     * or reload. Any thread.
     */
    public static void invalidateAll() {
        GENERATION.incrementAndGet();
        SERVER_GENERATION.incrementAndGet();
    }

    /** 0.18.0: the same for server views only ({@link AtmosConfig#serverView}); called at each server tick. Any thread. */
    public static void invalidateServer() {
        SERVER_GENERATION.incrementAndGet();
    }

    private static final java.util.concurrent.atomic.AtomicInteger GENERATION = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger SERVER_GENERATION = new java.util.concurrent.atomic.AtomicInteger();

    /** A value and the generation it was read in; the value is final, so a reader never sees a torn pair. */
    private static final class Cached<T> {
        volatile int gen;
        final T value;

        Cached(int gen, T value) {
            this.gen = gen;
            this.value = value;
        }
    }

    private volatile Cached<T> cached;

    /**
     * A COLOR option's value as 0xRRGGBB (0.6.5). Accepts {@code #RRGGBB}, {@code RRGGBB}, {@code #RGB} and
     * {@code 0xRRGGBB}; anything else gives the default, so a typo never breaks the game.
     */
    public int rgb() {
        Object raw = get();
        // 0.14.0 (PF-ATM-3): callers read this every frame; Forge hands back the same String until the value
        // changes, so the parse (trim, substring, new strings) runs once per change.
        Rgb last = rgb;
        if (last != null && raw == last.raw && raw != null) {
            return last.value;
        }
        int parsed = parseRgb(raw instanceof String text ? text : null);
        if (parsed < 0) {
            Object def = value.getDefault();
            parsed = Math.max(parseRgb(def instanceof String text ? text : null), 0);
        }
        rgb = new Rgb(raw, parsed);
        return parsed;
    }

    /** 0.14.0: the last raw value {@link #rgb()} parsed (by identity) and its result; one object since 0.18.0, for any thread. */
    private record Rgb(Object raw, int value) {
    }

    private volatile Rgb rgb;

    static int parseRgb(String text) {
        return com.solarbiscuit.atmosphera.lib.util.Colors.parseRgb(text);
    }

    public String path() {
        return path;
    }

    public ChangeTier tier() {
        return tier;
    }

    /** 0.17.7: a slider whose lowest value 0 reads "Off" instead of "0" or "0%". */
    boolean offAtZero;

    /**
     * 0.17.7: the slider shows "Off" at 0 (a strength where 0 turns the effect off). For percentage and integer sliders
     * only. Returns this option.
     */
    public AtmosOption<T> offAtZero() {
        if (control != Control.PERCENT && control != Control.SLIDER) {
            throw new IllegalStateException("offAtZero is for sliders only: " + path);
        }
        offAtZero = true;
        return this;
    }

    /** 0.17.7: the text a slider of this option shows for a value (percent sliders in whole percent). */
    String sliderText(int value) {
        if (offAtZero && value == 0) {
            return "Off";
        }
        return control == Control.PERCENT ? value + "%" : Integer.toString(value);
    }

    /** True when the option is set in the TOML only and not shown in Video Settings (0.8.3). */
    public boolean isFileOnly() {
        return fileOnly || control == Control.COLOR || control == Control.LIST || control == Control.TEXT;
    }

    /** 0.15.0: the mod whose icon and live status the row shows (a whole-mod switch), or null. */
    String moduleId;

    Component displayName() {
        return Component.translatableWithFallback(nameKey, name);
    }

    // ---- 0.15.0: values from and for files (profiles) ----

    /** The value as a file holds it: an enum by its name, everything else as it is. */
    Object fileValue() {
        return toFile(get());
    }

    Object defaultFileValue() {
        return toFile(value.getDefault());
    }

    private static Object toFile(Object v) {
        return v instanceof Enum<?> e ? e.name() : v;
    }

    /** A file's value as this option's type, or null when it is of the wrong kind or out of range. */
    Object fromFile(Object raw) {
        Object v = switch (control) {
            case TOGGLE -> raw instanceof Boolean ? raw : null;
            // 0.18.0 (MIXOPT-018): a whole number that fits an int (2^32 read as 0)
            case SLIDER -> raw instanceof Number n && n.doubleValue() == (double) (int) n.doubleValue()
                    ? (Object) (int) n.doubleValue() : null;
            case PERCENT -> raw instanceof Number n && Double.isFinite(n.doubleValue()) ? (Object) n.doubleValue() : null;
            case CYCLE -> constant(raw);
            case COLOR, TEXT -> raw instanceof String ? raw : null;
            case LIST -> raw instanceof java.util.List<?> list && list.stream().allMatch(e -> e instanceof String)
                    ? java.util.List.copyOf(list) : null;
        };
        return v != null && owner.accepts(path, v) ? v : null;
    }

    private Object constant(Object raw) {
        if (raw instanceof String text) {
            for (Object c : enumClass.getEnumConstants()) {
                if (((Enum<?>) c).name().equalsIgnoreCase(text.trim())) {
                    return c;
                }
            }
        }
        return null;
    }

    /** Sets a value {@link #fromFile} accepted; nothing happens (and no file is written) when it is the current one. */
    @SuppressWarnings("unchecked")
    boolean setIfChanged(Object typed) {
        if (Objects.equals(get(), typed)) {
            return false;
        }
        set((T) typed);
        return true;
    }

    Component displayTooltip() {
        String key = nameKey + ".tooltip";
        String tier = switch (this.tier) {
            case LIVE -> "";
            case RECOMPILE -> "\n\nApplying recompiles the terrain shaders.";
            case REMESH -> "\n\nApplying rebuilds all chunks.";
        };
        return Component.translatableWithFallback(key, tooltip).append(Component.literal(tier));
    }

    /** Returns this option's tier if its value changed since the last apply (and remembers the new value). */
    ChangeTier collectChange() {
        Object now;
        try {
            now = value.get();
        } catch (IllegalStateException notLoaded) {
            return null;
        }
        boolean first = lastApplied == null;
        boolean changed = !Objects.equals(now, lastApplied);
        lastApplied = now;
        return changed && !first ? tier : null;
    }
}
