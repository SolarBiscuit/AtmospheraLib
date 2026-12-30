package com.solarbiscuit.atmosphera.lib.options;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One-time rewrites of a saved setting when its meaning changes between versions (0.11.0 "Shared"), run in the mod's
 * constructor, before Forge reads the file. The new version adds a marker key to its spec; a file without that marker
 * was written before the change, and its value is converted once (Forge then writes the marker).
 * <p>
 * 0.24.0 (LB-18): {@link #file} reads the file once for all of a mod's rewrites and writes it once, when one of them changed it.
 */
public final class ConfigMigration {
    /** What a migration changed: the old and the new value text. */
    public record Change(String before, String after) {
    }

    private ConfigMigration() {
    }

    /** The rewrites of {@code config/Atmosphera/<fileName>}: any number of {@link Session#rewrite}, then {@link Session#save}. */
    public static Session file(String fileName, Logger logger) {
        return new Session(AtmosPaths.file(fileName), logger);
    }

    /**
     * Converts one value in {@code config/Atmosphera/<fileName>}, for a mod with a single rewrite; see {@link Session#rewrite}.
     *
     * @return the change made, or null when nothing was changed (no file, already converted, no match, or an error,
     *         which is logged as a warning naming {@code what})
     */
    public static Change rewrite(String fileName, String marker, String section, Pattern value,
                                 UnaryOperator<String> convert, Logger logger, String what) {
        Session session = file(fileName, logger);
        Change change = session.rewrite(marker, section, value, convert, what, null);
        return session.save() ? change : null;
    }

    /** One file, read once. A rewrite sees what the ones before it changed; the file itself changes in {@link #save} only. */
    public static final class Session {
        private final Path file;
        private final Logger logger;
        private final String original;
        private String text;
        private final List<Runnable> told = new ArrayList<>();

        Session(Path file, Logger logger) {
            this.file = file;
            this.logger = logger;
            String read = null;
            try {
                read = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
            } catch (IOException | RuntimeException e) {
                logger.warn("[Atmosphera] Could not read {} to convert its settings: {}", file, e.toString());
            }
            original = read;
            text = read;
        }

        /** The file as it is with the rewrites so far, or null when there is none (or it could not be read). */
        public String text() {
            return text;
        }

        /**
         * Converts one value. A rewrite that fails is a warning naming {@code what}; it leaves the text as it was, and the others
         * go on.
         *
         * @param marker  a key the new version writes; present means the file is already converted
         * @param section a TOML table name to search in (its lines up to the next table), or null for the whole file
         * @param value   a pattern whose group 2 is the value text (group 1 typically the key and the equals sign)
         * @param convert the new value text, or null to leave the file alone (for example an unchanged default)
         * @param message logged once the change is in the file, with the old and the new value for its two {@code {}}; or null
         * @return the change made, or null when nothing was changed
         */
        public Change rewrite(String marker, String section, Pattern value, UnaryOperator<String> convert, String what,
                              String message) {
            if (text == null) {
                return null;
            }
            try {
                // 0.18.0 (MIXOPT-019): the marker as a word of its own; a longer key that contains it is not it
                if (Pattern.compile("(?<![A-Za-z0-9_-])" + Pattern.quote(marker) + "(?![A-Za-z0-9_-])").matcher(text).find()) {
                    return null;
                }
                int from = 0;
                int to = text.length();
                if (section != null) {
                    Matcher head = Pattern.compile("(?m)^\\s*\\[" + Pattern.quote(section) + "\\]\\s*(#.*)?$").matcher(text);
                    if (!head.find()) {
                        return null;
                    }
                    from = head.end();
                    Matcher next = Pattern.compile("(?m)^\\s*\\[").matcher(text);
                    to = next.find(from) ? next.start() : text.length();
                }
                Matcher m = value.matcher(text).region(from, to);
                if (!m.find()) {
                    return null;
                }
                String before = m.group(2);
                String after = convert.apply(before);
                if (after == null) {
                    return null;
                }
                // 0.11.1: the marker goes in with the value, so a game stopped before Forge saves the file cannot convert
                // it a second time on the next launch.
                text = text.substring(0, m.start(2)) + after + text.substring(m.end(2)) + System.lineSeparator() + "# " + marker
                        + ": converted by Atmosphera" + System.lineSeparator();
                if (message != null) {
                    told.add(() -> logger.info(message, before, after));
                }
                return new Change(before, after);
            } catch (RuntimeException e) {
                logger.warn("[Atmosphera] Could not convert the {} in {}: {}", what, file, e.toString());
                return null;
            }
        }

        /** Writes the file when a rewrite changed it, and logs the rewrites' messages. False when it could not be written. */
        public boolean save() {
            if (text == null || text.equals(original)) {
                return true;
            }
            try {
                AtmosPaths.write(file, text);
            } catch (IOException | RuntimeException e) {
                logger.warn("[Atmosphera] Could not write the converted settings to {}: {}", file, e.toString());
                return false;
            }
            told.forEach(Runnable::run);
            told.clear();
            return true;
        }
    }
}
