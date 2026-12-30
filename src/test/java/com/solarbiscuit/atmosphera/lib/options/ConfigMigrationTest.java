package com.solarbiscuit.atmosphera.lib.options;

import com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change;
import com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.24.0 (LB-18): several rewrites of one file read it once and write it once, and leave the text the single ones left. */
class ConfigMigrationTest {
    private static final String NL = System.lineSeparator();
    private static final Pattern A = Pattern.compile("(?m)^(\\s*a\\s*=\\s*)([0-9.]+)");
    private static final Pattern B = Pattern.compile("(?m)^(\\s*b\\s*=\\s*)([0-9.]+)");
    private static final String OLD = "[one]\n\ta = 1.0\n[two]\n\ta = 5.0\n\tb = 2.0\n";
    @TempDir
    Path dir;

    private Path file(String text) throws IOException {
        Path file = Files.writeString(dir.resolve("mod-client.toml"), text);
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000_000_000L));
        return file;
    }

    private static Session open(Path file) {
        return new Session(file, LoggerFactory.getLogger("ConfigMigrationTest"));
    }

    private static boolean untouched(Path file) throws IOException {
        return Files.getLastModifiedTime(file).toMillis() == 1_000_000_000_000L;
    }

    @Test
    void theTextIsWhatSingleRewritesLeft() throws IOException {
        Path file = file(OLD);
        Session session = open(file);
        assertEquals(new Change("5.0", "6"), session.rewrite("a_scale", "two", A, v -> "6", "a", null));
        assertEquals(new Change("2.0", "3"), session.rewrite("b_scale", null, B, v -> "3", "b", "{} to {}"));
        assertTrue(session.save());
        String expected = "[one]\n\ta = 1.0\n[two]\n\ta = 6\n\tb = 3\n" + NL + "# a_scale: converted by Atmosphera" + NL
                + NL + "# b_scale: converted by Atmosphera" + NL;
        assertEquals(expected, Files.readString(file));
        Session again = open(file);
        assertNull(again.rewrite("a_scale", "two", A, v -> "7", "a", null), "the marker is there now");
        assertNull(again.rewrite("b_scale", null, B, v -> "7", "b", null));
    }

    @Test
    void theFileIsReadOnceAndWrittenOnce() throws IOException {
        Path file = file(OLD);
        Session session = open(file);
        Files.writeString(file, "gone"); // a second read would see this
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000_000_000L));
        session.rewrite("a_scale", "two", A, v -> "6", "a", null);
        session.rewrite("b_scale", null, B, v -> "3", "b", null);
        assertTrue(untouched(file), "nothing is written before save()");
        assertTrue(session.save());
        assertTrue(Files.readString(file).startsWith("[one]"));
    }

    @Test
    void nothingChangedNothingWritten() throws IOException {
        Path file = file(OLD);
        Session session = open(file);
        assertNull(session.rewrite("a", "two", A, v -> "6", "a", null), "the marker is a key of the file");
        assertNull(session.rewrite("m", "three", A, v -> "6", "a", null), "no such section");
        assertNull(session.rewrite("m", null, A, v -> null, "a", null), "a default is left alone");
        assertEquals(OLD, session.text());
        assertTrue(session.save());
        assertTrue(untouched(file));
    }

    @Test
    void aStepThatFailsStopsNoOther() throws IOException {
        Path file = file(OLD);
        Session session = open(file);
        assertNull(session.rewrite("m", null, A, v -> {
            throw new NumberFormatException(v);
        }, "a", null));
        assertEquals(OLD, session.text());
        assertEquals(new Change("2.0", "3"), session.rewrite("b_scale", null, B, v -> "3", "b", null));
        assertTrue(session.save());
        assertTrue(Files.readString(file).contains("b = 3"));
    }

    @Test
    void noFileAndNoTextAreNoTrouble() throws IOException {
        Session none = open(dir.resolve("none.toml"));
        assertNull(none.text());
        assertNull(none.rewrite("m", null, A, v -> "6", "a", null));
        assertTrue(none.save());
        assertFalse(Files.exists(dir.resolve("none.toml")));
        Session broken = open(Files.write(dir.resolve("broken.toml"), new byte[] {(byte) 0xFF, (byte) 0xFE, 0}));
        assertNull(broken.text());
        assertTrue(broken.save());
    }

    /** A folder of that name with something in it can be neither replaced nor written. */
    @Test
    void aFailedWriteIsToldAndLeavesNoCopy() throws IOException {
        Path file = file(OLD);
        Session session = open(file);
        session.rewrite("b_scale", null, B, v -> "3", "b", null);
        Files.delete(file);
        Files.createDirectories(file.resolve("inside"));
        assertFalse(session.save());
        assertFalse(Files.exists(dir.resolve("mod-client.toml.tmp")));
    }
}
