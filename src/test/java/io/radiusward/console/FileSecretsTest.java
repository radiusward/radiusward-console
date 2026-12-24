/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileSecretsTest {

    @TempDir
    Path dir;

    private Path file(String name, String content) throws IOException {
        return Files.writeString(dir.resolve(name), content);
    }

    @Test
    void aFileGivesTheSettingAsTheEnvironmentWouldWithoutItsLineBreak() throws IOException {
        Map<String, String> env = Map.of(
                "QUARKUS_DATASOURCE_PASSWORD_FILE", file("db", "s3cret\n").toString(),
                "RADIUSWARD_COA_API_TOKEN_FILE", file("token", "tok en\r\n").toString(),
                "CONSOLE_CODES_ISSUER_FILE", file("issuer", "two\nlines").toString());
        SmallRyeConfig config = new SmallRyeConfigBuilder().withSources(new FileSecrets(env)).build();
        assertEquals("s3cret", config.getValue("quarkus.datasource.password", String.class), "mapped like QUARKUS_DATASOURCE_PASSWORD");
        assertEquals("tok en", config.getValue("RADIUSWARD_COA_API_TOKEN", String.class), "one CRLF dropped, inner space kept");
        assertEquals("two\nlines", config.getValue("console.codes.issuer", String.class), "only the last line break goes");
    }

    @Test
    void otherVariablesAndTheConsolesOwnFileSettingsAreLeftAlone() {
        Map<String, String> read = FileSecrets.read(Map.of(
                "SSL_CERT_FILE", "/no/such/file",
                "CONSOLE_INITIAL_ADMIN_PASSWORD_FILE", "/run/secrets/admin-not-read-here",
                "CONSOLE_SECRETS_KEY_FILE", "/made/at/first/start",
                "QUARKUS_FILE", "/nothing",
                "PATH", "/usr/bin"));
        assertTrue(read.isEmpty(), read.toString());
    }

    @Test
    void aMissingEmptyOrHugeFileOrBothWaysAtOnceStopTheStartWithoutShowingTheSecret() throws IOException {
        assertRefused(Map.of("QUARKUS_DATASOURCE_PASSWORD_FILE", dir.resolve("nope").toString()), "there is no file");
        assertRefused(Map.of("QUARKUS_DATASOURCE_PASSWORD_FILE", file("empty", "\n").toString()), "is empty");
        assertRefused(Map.of("QUARKUS_DATASOURCE_PASSWORD_FILE", " "), "should name a file");
        assertRefused(Map.of("QUARKUS_DATASOURCE_PASSWORD_FILE", file("big", "x".repeat(FileSecrets.MAX_BYTES + 1)).toString()),
                "larger than 64 KiB");
        assertRefused(Map.of("QUARKUS_DATASOURCE_PASSWORD_FILE", dir.toString()), "there is no file");
        IllegalArgumentException both = assertRefused(Map.of(
                "QUARKUS_DATASOURCE_PASSWORD_FILE", file("db", "hidden-secret").toString(),
                "QUARKUS_DATASOURCE_PASSWORD", "plain"), "Both QUARKUS_DATASOURCE_PASSWORD and QUARKUS_DATASOURCE_PASSWORD_FILE");
        assertFalse(both.getMessage().contains("hidden-secret"));
    }

    @Test
    void anUnreadableFileSaysTheConsolesUserMustReadIt() throws IOException {
        Path locked = file("locked", "secret");
        if (!locked.toFile().setReadable(false, false) || Files.isReadable(locked)) {
            return; // running as root: every file is readable
        }
        IllegalArgumentException e = assertRefused(Map.of("CONSOLE_X_FILE", locked.toString()), "cannot read");
        assertTrue(e.getMessage().contains("must be able to read it"), e.getMessage());
        assertFalse(e.getMessage().contains("secret\""));
    }

    @Test
    void everyConsoleSettingThatNamesAFileIsLeftToTheConsole() throws IOException {
        Pattern key = Pattern.compile("\"(console\\.[a-z.-]+-file)\"");
        Set<String> found = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path p : sources.filter(f -> f.toString().endsWith(".java")).toList()) {
                Matcher m = key.matcher(Files.readString(p));
                while (m.find()) {
                    found.add(m.group(1).toUpperCase().replace('.', '_').replace('-', '_'));
                }
            }
        }
        assertFalse(found.isEmpty());
        assertEquals(found, new TreeSet<>(FileSecrets.PATH_SETTINGS), "a new *-file setting must be added to FileSecrets.PATH_SETTINGS");
    }

    private static IllegalArgumentException assertRefused(Map<String, String> env, String says) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FileSecrets.read(env));
        assertTrue(e.getMessage().contains(says), e.getMessage());
        return e;
    }
}
