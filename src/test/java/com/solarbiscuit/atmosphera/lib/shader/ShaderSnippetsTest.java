package com.solarbiscuit.atmosphera.lib.shader;

import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.FeatureRegistry;
import com.solarbiscuit.atmosphera.lib.testsupport.FamilyBoot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The family's terrain-shader snippets. All snippets of one hook are pasted into the same program, so a global name two
 * features declare (a function, a define, a uniform or constant) breaks the compile as soon as both are active in one
 * pass. And the snippet texts are built with {@code "...".formatted(...)}: a placeholder without an argument throws at
 * registration, an argument without a placeholder is silently dropped, and a GLSL {@code %} left unescaped eats one.
 */
class ShaderSnippetsTest {
    /** java.util.Formatter's specifier grammar. */
    private static final Pattern SPEC = Pattern.compile("%(\\d+\\$)?([-#+ 0,(<]*)?(\\d+)?(\\.\\d+)?([tT])?([a-zA-Z%])");
    /** Conversions a snippet builder has any business using. */
    private static final String CONVERSIONS = "sdfxXeEgGc%n";
    /** A function definition or prototype at global scope: type name( */
    private static final Pattern FUNCTION = Pattern.compile("^\\s*(?:\\w+\\s+)*?(\\w+)\\s+([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern DEFINE = Pattern.compile("^\\s*#\\s*define\\s+([A-Za-z_]\\w*)");
    private static final Pattern GLOBAL = Pattern.compile(
            "^\\s*(?:(?:uniform|const|flat|smooth|noperspective|in|out|highp|mediump|lowp|layout\\s*\\([^)]*\\))\\s+)*"
                    + "([A-Za-z_]\\w*)\\s+([A-Za-z_]\\w*)\\s*(?:\\[[^\\]]*\\])?\\s*(?:=|;)");
    private static final java.util.Set<String> NOT_TYPES = java.util.Set.of("return", "else", "if", "for", "while", "struct");

    @BeforeAll
    static void boot() {
        FamilyBoot.boot();
    }

    @Test
    void featureIdsAndMacrosAreUnique() {
        Map<String, AtmosFeature> ids = new HashMap<>(), macros = new HashMap<>();
        for (AtmosFeature f : FeatureRegistry.all()) {
            assertNull(ids.put(f.id(), f), "feature id registered twice: " + f.id());
            AtmosFeature other = macros.put(f.macro(), f);
            assertNull(other, "features " + f.id() + " and " + (other == null ? "" : other.id()) + " share the macro " + f.macro());
        }
        for (ShaderSnippets.Snippet s : snippets()) {
            assertTrue(FeatureRegistry.all().contains(s.feature()), "snippet of an unregistered feature " + s.feature().id());
        }
    }

    @Test
    void globalNamesAreUniqueAcrossFeatures() {
        List<String> clashes = clashes(snippets());
        assertTrue(clashes.isEmpty(), "global names declared by more than one feature in the same program and pass:\n"
                + String.join("\n", clashes));
    }

    @Test
    void formatArgumentsMatchPlaceholders() throws IOException {
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (Path file : familySources()) {
            String src = Files.readString(file);
            for (FormatCall call : formatCalls(src)) {
                checked++;
                String problem = check(call);
                if (problem != null) {
                    problems.add(FamilyBoot.root().relativize(file) + ":" + call.line() + ": " + problem);
                }
            }
        }
        assertTrue(checked >= 10, "found only " + checked + " .formatted(...) calls on literals; is the scan broken?");
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void oraclesCatchBrokenInput() {
        // A placeholder too many, an argument too many, a GLSL modulo, explicit and relative indexes, %% and %n.
        assertTrue(check(new FormatCall("%s and %s", 1, 1)).contains("2 placeholders"));
        assertTrue(check(new FormatCall("%s", 2, 1)).contains("1 placeholder"));
        assertTrue(check(new FormatCall("int r = i % b;", 1, 1)).contains("% b"));
        assertNull(check(new FormatCall("%2$s %1$s %<s 100%% %n", 2, 1)));
        String src = "class A { String a = \"\"\"\n    vec3 %s = %s;\n    \"\"\".formatted(x, f(y, z));\n"
                + "  String b = \"x\" + \"%d%%\".formatted(n); }";
        List<FormatCall> calls = formatCalls(src);
        assertEquals(List.of(2, 1), calls.stream().map(FormatCall::args).toList());
        assertEquals("vec3 %s = %s;\n", calls.get(0).format());
        // Two features declaring the same function in overlapping passes; a third in a disjoint pass is fine.
        AtmosFeature a = FeatureRegistry.all().get(0), b = FeatureRegistry.all().get(1);
        List<ShaderSnippets.Snippet> fake = List.of(
                new ShaderSnippets.Snippet(a, ShaderHook.FRAG_DECL, ShaderSnippets.PASS_ALL, 0, "float helper(float x) {\n    return x;\n}\n"),
                new ShaderSnippets.Snippet(b, ShaderHook.FRAG_DECL, ShaderSnippets.PASS_SOLID, 0, "#define B_ON 1\nfloat helper(float x) { return x; }\n"),
                new ShaderSnippets.Snippet(b, ShaderHook.VERT_DECL, ShaderSnippets.PASS_ALL, 0, "float helper(float x) { return x; }\n"),
                // shared code behind a real include guard is fine; behind a plain #ifndef it is not
                new ShaderSnippets.Snippet(a, ShaderHook.LOD_DECL, ShaderSnippets.PASS_ALL, 0,
                        "#ifndef SHARED\n#define SHARED\nfloat shared(float x) { return x; }\n#endif\n#ifndef FLAG\nfloat flagged() { return 1.0; }\n#endif\n"),
                new ShaderSnippets.Snippet(b, ShaderHook.LOD_DECL, ShaderSnippets.PASS_ALL, 0,
                        "#ifndef SHARED\n#define SHARED\nfloat shared(float x) { return x; }\n#endif\n#ifndef FLAG\nfloat flagged() { return 1.0; }\n#endif\n"));
        List<String> clashes = clashes(fake);
        assertEquals(2, clashes.size(), String.join("\n", clashes));
        assertTrue(clashes.get(0).contains("helper"), clashes.get(0));
        assertTrue(clashes.get(1).contains("lod flagged"), clashes.get(1));
    }

    // ---- global names ----

    /** One line per global name that two features declare in the same program (hook group) with overlapping passes. */
    static List<String> clashes(List<ShaderSnippets.Snippet> snippets) {
        record Decl(AtmosFeature feature, int passes, String hook, Set<String> guards) {
        }
        Map<String, List<Decl>> byName = new LinkedHashMap<>();
        for (ShaderSnippets.Snippet s : snippets) {
            String program = program(s.hook());
            if (program == null) {
                continue;
            }
            for (Name name : globalNames(s.code())) {
                byName.computeIfAbsent(program + " " + name.name(), k -> new ArrayList<>())
                        .add(new Decl(s.feature(), s.passes(), s.hook().name(), name.guards()));
            }
        }
        List<String> out = new ArrayList<>();
        byName.forEach((key, decls) -> {
            for (int i = 0; i < decls.size(); i++) {
                for (int j = i + 1; j < decls.size(); j++) {
                    Decl x = decls.get(i), y = decls.get(j);
                    boolean sameGuard = x.guards().stream().anyMatch(y.guards()::contains);
                    if (x.feature() != y.feature() && (x.passes() & y.passes()) != 0 && !sameGuard) {
                        out.add(key + ": " + x.feature().id() + " (" + x.hook() + ") and " + y.feature().id() + " (" + y.hook() + ")");
                        return;
                    }
                }
            }
        });
        return out;
    }

    /** The program a global-scope hook's text lands in; null for hooks inside a function body. */
    private static String program(ShaderHook hook) {
        return switch (hook) {
            case VERT_DECL -> "terrain.vsh";
            case FRAG_DECL -> "terrain.fsh";
            case LOD_DECL -> "lod";
            case LOD_SURFACE_DECL -> "lod_surface";
            default -> null;
        };
    }

    /**
     * A global name and the include guards around it: each {@code #ifndef G} directly followed by {@code #define G}.
     * Two features may declare the same name when the copies share a guard: the second copy is skipped by the
     * preprocessor (Gale's waving features share GALE_DECL this way; Torrente nests TORRENTE_SWELL_DECL in per-stage
     * guards).
     */
    record Name(String name, Set<String> guards) {
    }

    private static final Pattern IFNDEF = Pattern.compile("^\\s*#\\s*ifndef\\s+(\\w+)");
    private static final Pattern IF_ANY = Pattern.compile("^\\s*#\\s*if");
    private static final Pattern ENDIF = Pattern.compile("^\\s*#\\s*endif");

    /** Names declared at brace depth 0: functions (definitions and prototypes), #defines, globals and constants. */
    static List<Name> globalNames(String code) {
        List<Name> names = new ArrayList<>();
        java.util.ArrayDeque<String> conditionals = new java.util.ArrayDeque<>(); // "" for a non-guard #if
        int depth = 0;
        String[] lines = stripComments(code).split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher ifndef = IFNDEF.matcher(line);
            if (ifndef.find()) {
                String next = i + 1 < lines.length ? lines[i + 1] : "";
                Matcher define = DEFINE.matcher(next);
                boolean guard = define.find() && define.group(1).equals(ifndef.group(1));
                conditionals.push(guard ? ifndef.group(1) : "");
                continue;
            }
            if (IF_ANY.matcher(line).find()) {
                conditionals.push("");
                continue;
            }
            if (ENDIF.matcher(line).find()) {
                conditionals.poll();
                continue;
            }
            if (depth == 0) {
                Set<String> guard = new java.util.HashSet<>(conditionals);
                guard.remove("");
                Matcher d = DEFINE.matcher(line);
                Matcher f = FUNCTION.matcher(line);
                Matcher g = GLOBAL.matcher(line);
                if (d.find()) {
                    names.add(new Name(d.group(1), guard));
                } else if (f.find() && !NOT_TYPES.contains(f.group(1))) {
                    names.add(new Name(f.group(2), guard));
                } else if (g.find() && !NOT_TYPES.contains(g.group(1))) {
                    names.add(new Name(g.group(2), guard));
                }
            }
            if (!line.trim().startsWith("#")) {
                for (char c : line.toCharArray()) {
                    if (c == '{') depth++;
                    else if (c == '}') depth--;
                }
            }
        }
        return names;
    }

    private static String stripComments(String code) {
        return code.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\n]*", "");
    }

    @SuppressWarnings("unchecked")
    private static List<ShaderSnippets.Snippet> snippets() {
        try {
            Field f = ShaderSnippets.class.getDeclaredField("SNIPPETS");
            f.setAccessible(true);
            synchronized (ShaderSnippets.class) {
                return List.copyOf((List<ShaderSnippets.Snippet>) f.get(null));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("ShaderSnippets.SNIPPETS changed; update the test", e);
        }
    }

    // ---- .formatted(...) ----

    /** A {@code "<format>".formatted(<args>)} call: the literal's value, its argument count, its line. */
    record FormatCall(String format, int args, int line) {
    }

    /** Every main source file of the six mods. */
    private static List<Path> familySources() throws IOException {
        List<Path> out = new ArrayList<>();
        for (FamilyBoot.ModEntry mod : FamilyBoot.boot()) {
            try (Stream<Path> files = Files.walk(mod.folder().resolve("src/main/java"))) {
                files.filter(p -> p.toString().endsWith(".java")).sorted().forEach(out::add);
            }
        }
        return out;
    }

    /** The problem with one call, or null. */
    static String check(FormatCall call) {
        Matcher m = SPEC.matcher(call.format());
        int ordinary = 0, explicit = 0;
        while (m.find()) {
            String flags = m.group(2) == null ? "" : m.group(2);
            char conversion = m.group(6).charAt(0);
            if (CONVERSIONS.indexOf(conversion) < 0 || flags.contains(" ") || m.group(5) != null) {
                return "'" + m.group() + "' is not a placeholder a snippet means (a GLSL % operator? write %%)";
            }
            if (conversion == '%' || conversion == 'n' || flags.contains("<")) {
                continue;
            }
            if (m.group(1) != null) {
                explicit = Math.max(explicit, Integer.parseInt(m.group(1).substring(0, m.group(1).length() - 1)));
            } else {
                ordinary++;
            }
        }
        int needed = Math.max(ordinary, explicit);
        if (needed != call.args()) {
            return needed + " placeholder" + (needed == 1 ? "" : "s") + " but " + call.args() + " argument"
                    + (call.args() == 1 ? "" : "s");
        }
        return null;
    }

    /** Every {@code .formatted(} whose receiver is a string literal or text block, in source order. */
    static List<FormatCall> formatCalls(String src) {
        List<FormatCall> out = new ArrayList<>();
        int at = 0;
        while ((at = src.indexOf(".formatted(", at)) >= 0) {
            int end = at;
            while (end > 0 && Character.isWhitespace(src.charAt(end - 1))) {
                end--;
            }
            String literal = null;
            if (src.startsWith("\"\"\"", end - 3)) {
                int open = src.lastIndexOf("\"\"\"", end - 4);
                if (open >= 0) {
                    int body = src.indexOf('\n', open) + 1;
                    literal = src.substring(body, end - 3).stripIndent().translateEscapes();
                }
            } else if (end > 0 && src.charAt(end - 1) == '"') {
                int open = end - 2;
                while (open >= 0 && (src.charAt(open) != '"' || open > 0 && src.charAt(open - 1) == '\\')) {
                    open--;
                }
                if (open >= 0) {
                    literal = src.substring(open + 1, end - 1).translateEscapes();
                }
            }
            int args = countArgs(src, at + ".formatted(".length());
            if (literal != null && args >= 0) {
                out.add(new FormatCall(literal, args, 1 + (int) src.substring(0, at).chars().filter(c -> c == '\n').count()));
            }
            at += ".formatted(".length();
        }
        return out;
    }

    /** Top-level arguments of a call whose '(' ends just before {@code from}; -1 if the parenthesis never closes. */
    private static int countArgs(String src, int from) {
        int depth = 0, commas = 0;
        boolean any = false;
        for (int i = from; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '"' || c == '\'') {
                int close = i + 1;
                while (close < src.length() && (src.charAt(close) != c || src.charAt(close - 1) == '\\')) {
                    close++;
                }
                i = close;
                any = true;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
                any = true;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) {
                    return any ? commas + 1 : 0;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            } else if (!Character.isWhitespace(c)) {
                any = true;
            }
        }
        return -1;
    }
}
