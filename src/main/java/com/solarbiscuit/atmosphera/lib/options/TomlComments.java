package com.solarbiscuit.atmosphera.lib.options;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 0.23.0: the comment above a setting in the family's TOML files. Every comment has the same parts in the same order, so a
 * file can be read without the game:
 * <pre>
 * # Thickest haze (in game: Atmosphera &gt; Air and fog)
 * # How much of the farthest land clear air may hide, so mountains keep an outline.
 * # 1.0 = 100%. Default: 0.85 (85%). Applies at once.
 * #Range: 0.3 ~ 1.0
 * </pre>
 * {@link AtmosConfig} builds them from an option's declaration. A mod's own server or common file, declared with Forge's
 * builder, uses {@link #of} directly: {@code builder.comment(TomlComments.of("Drizzle share").about("...").percent(0.2)
 * .lines())}. This class is safe on a dedicated server. The last line (range, allowed values) is Forge's.
 */
public final class TomlComments {
    /** Longest line, the leading space included, so the files read well in a plain text editor. */
    static final int WIDTH = 110;
    static final String AT_ONCE = "Applies at once.";
    static final String RECOMPILE = "Applies at once; the terrain shaders are rebuilt (a short pause).";
    static final String REMESH = "Applies at once; all chunks are rebuilt (a few seconds).";
    static final String RESTART = "Applies after a restart of the game.";

    private final String name;
    private String place;
    private String text = "";
    private final List<String> values = new ArrayList<>();
    private String fact = "";
    private String applies = AT_ONCE;
    private String cost;

    private TomlComments(String name) {
        this.name = name;
    }

    /** Starts a comment with the setting's name as the game shows it. */
    public static TomlComments of(String name) {
        return new TomlComments(name);
    }

    /** Where the setting is in the game: "Page &gt; Group". Without it the comment says "only in this file". */
    public TomlComments inGame(String place) {
        this.place = place;
        return this;
    }

    /** What the setting does. */
    public TomlComments about(String text) {
        this.text = text;
        return this;
    }

    /** One line for each value of a choice, in the enum's order. */
    public TomlComments values(Enum<?>[] constants, String... meanings) {
        if (constants.length != meanings.length) {
            throw new IllegalArgumentException(name + ": " + constants.length + " values, " + meanings.length + " explained");
        }
        for (int i = 0; i < constants.length; i++) {
            values.add(constants[i].name() + ": " + meanings[i]);
        }
        return this;
    }

    /** A multiplier or share where 1.0 is 100 %. */
    public TomlComments percent(double defaultValue) {
        fact = "1.0 = 100%. Default: " + defaultValue + " (" + percentText(defaultValue) + ").";
        return this;
    }

    /** Any other value: a number, true or false, or a choice. */
    public TomlComments plain(Object defaultValue) {
        fact = "Default: " + (defaultValue instanceof Enum<?> e ? e.name() : String.valueOf(defaultValue)) + ".";
        return this;
    }

    TomlComments color(String defaultValue) {
        fact = "A color as \"#RRGGBB\". Default: \"" + defaultValue + "\".";
        return this;
    }

    TomlComments string(String defaultValue) {
        fact = "A text in quotes. Default: \"" + defaultValue + "\"" + (defaultValue.isEmpty() ? " (empty)." : ".");
        return this;
    }

    /** A list of strings. */
    public TomlComments list(List<String> defaultValue) {
        List<String> quoted = defaultValue.stream().map(s -> "\"" + s + "\"").toList();
        fact = "A list: [\"first\", \"second\"]. Default: [" + String.join(", ", quoted) + "]"
                + (quoted.isEmpty() ? " (empty)." : ".");
        return this;
    }

    /** When a change takes effect, as a whole sentence; "Applies at once." unless this is called. */
    public TomlComments applies(String sentence) {
        this.applies = sentence;
        return this;
    }

    TomlComments applies(ChangeTier tier) {
        return applies(switch (tier) {
            case LIVE -> AT_ONCE;
            case RECOMPILE -> RECOMPILE;
            case REMESH -> REMESH;
        });
    }

    /** What the setting costs (frame time, video memory), without "Cost:"; null leaves the line out. */
    public TomlComments cost(String cost) {
        this.cost = cost;
        return this;
    }

    /** The finished comment for Forge's {@code Builder.comment(String...)}. */
    public String[] lines() {
        List<String> out = new ArrayList<>();
        wrap(out, name + (place == null ? " (only in this file)" : " (in game: " + place + ")"), " ", " ");
        wrap(out, text, " ", " ");
        for (String value : values) {
            wrap(out, value, "   ", "     ");
        }
        wrap(out, fact + " " + applies, " ", " ");
        if (cost != null) {
            wrap(out, "Cost: " + cost, " ", " ");
        }
        return out.toArray(new String[0]);
    }

    /** The comment above a section. */
    public static String[] section(String text) {
        List<String> out = new ArrayList<>();
        wrap(out, text, " ", " ");
        return out.toArray(new String[0]);
    }

    /** The name the game shows for a value of a choice: its own title when it has one, else the constant in normal case. */
    static String valueName(Enum<?> constant) {
        String title = constant.toString();
        return title.equals(constant.name()) ? normalCase(title) : title;
    }

    /** "light_shafts" becomes "Light Shafts"; "VANILLA_PLUS" becomes "Vanilla Plus". */
    static String normalCase(String constant) {
        StringBuilder out = new StringBuilder(constant.length());
        for (String word : constant.split("_")) {
            if (word.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1).toLowerCase(Locale.ROOT));
        }
        return out.toString();
    }

    /** 0.025 becomes "2.5%". */
    static String percentText(double value) {
        return BigDecimal.valueOf(value).movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }

    private static void wrap(List<String> out, String text, String first, String next) {
        StringBuilder line = new StringBuilder(first);
        boolean empty = true;
        for (String word : text.trim().split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            if (!empty && line.length() + 1 + word.length() > WIDTH) {
                out.add(line.toString());
                line = new StringBuilder(next);
                empty = true;
            }
            if (!empty) {
                line.append(' ');
            }
            line.append(word);
            empty = false;
        }
        if (!empty) {
            out.add(line.toString());
        }
    }
}
