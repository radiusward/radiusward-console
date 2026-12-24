/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.smallrye.config.EnvConfigSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Secrets from files: an environment variable {@code X_FILE} holding a path gives the setting {@code X} the content of
 * that file, so passwords can come from Docker or Kubernetes secrets and systemd credentials instead of plain
 * environment values. {@code QUARKUS_DATASOURCE_PASSWORD_FILE=/run/secrets/console_db} sets
 * {@code quarkus.datasource.password}, matched exactly as Quarkus matches {@code QUARKUS_DATASOURCE_PASSWORD}.
 *
 * <p>Only variables starting with {@code QUARKUS_}, {@code CONSOLE_} or {@code RADIUSWARD_} count, so unrelated ones
 * such as {@code SSL_CERT_FILE} are left alone, and so are the console's own settings that already name a file
 * ({@link #PATH_SETTINGS}). One trailing line break is dropped. A missing, unreadable, empty or oversized file, or
 * both {@code X} and {@code X_FILE} set, stops the start; the message names the variable and the path, never the
 * content. Found by Quarkus through {@code META-INF/services}; the admin tool adds it to its own configuration.
 */
public final class FileSecrets extends EnvConfigSource {

    /** Just above the environment (300): the same place in the order, as the value of an environment variable. */
    static final int ORDINAL = 301;

    static final String SUFFIX = "_FILE";
    static final int MAX_BYTES = 64 * 1024;

    /** Console settings whose value is itself a path, read by the console: not secrets to read here. */
    static final Set<String> PATH_SETTINGS = Set.of("CONSOLE_INITIAL_ADMIN_PASSWORD_FILE", "CONSOLE_SECRETS_KEY_FILE");

    private static final Set<String> PREFIXES = Set.of("QUARKUS_", "CONSOLE_", "RADIUSWARD_");

    public FileSecrets() {
        this(System.getenv());
    }

    FileSecrets(Map<String, String> env) {
        super(read(env), ORDINAL);
    }

    @Override
    public String getName() {
        return "secrets from *_FILE variables";
    }

    /** The settings the {@code *_FILE} variables in {@code env} give, by their environment names. */
    static Map<String, String> read(Map<String, String> env) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : new TreeMap<>(env).entrySet()) {
            String name = e.getKey();
            if (!name.endsWith(SUFFIX) || PATH_SETTINGS.contains(name) || PREFIXES.stream().noneMatch(name::startsWith)) {
                continue;
            }
            String target = name.substring(0, name.length() - SUFFIX.length());
            if (PREFIXES.contains(target + "_")) {
                continue; // just QUARKUS_FILE and the like: no setting
            }
            if (env.containsKey(target)) {
                throw new IllegalArgumentException("Both " + target + " and " + name + " are set; use one of them.");
            }
            out.put(target, content(name, e.getValue()));
        }
        return out;
    }

    private static String content(String variable, String location) {
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException(variable + " is empty; it should name a file.");
        }
        Path file = Path.of(location.strip());
        try {
            if (!Files.isRegularFile(file)) {
                throw new IllegalArgumentException(variable + ": there is no file " + file + ".");
            }
            if (Files.size(file) > MAX_BYTES) {
                throw new IllegalArgumentException(variable + ": " + file + " is larger than " + MAX_BYTES / 1024
                        + " KiB; it should hold one secret.");
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            if (text.endsWith("\r\n")) {
                text = text.substring(0, text.length() - 2);
            } else if (text.endsWith("\n")) {
                text = text.substring(0, text.length() - 1);
            }
            if (text.isEmpty()) {
                throw new IllegalArgumentException(variable + ": " + file + " is empty.");
            }
            return text;
        } catch (IOException ex) {
            throw new IllegalArgumentException(variable + ": cannot read " + file + " (" + ex.getClass().getSimpleName()
                    + "); the console's user must be able to read it.", ex);
        }
    }
}
