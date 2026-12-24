/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import io.quarkus.scheduler.Scheduled;
import io.radiusward.console.codes.SecretBox;
import io.smallrye.config.ConfigValue;
import io.smallrye.config.SmallRyeConfig;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.eclipse.microprofile.config.Config;
import org.jboss.logging.Logger;

/**
 * The effective value of every setting in {@link SettingsRegistry}, in three layers: the built-in default (the
 * console's own {@code application.properties}), a value saved on the Settings page, and a value fixed by the
 * configuration (environment, {@code config/application.properties}, a system property, an {@code X_FILE} secret),
 * which wins and can't be changed on the page. Read from one snapshot; every few seconds the console checks whether
 * another replica saved and then reloads, so a change applies everywhere within {@code console.settings.poll}.
 */
@ApplicationScoped
public class Settings {

    private static final Logger LOG = Logger.getLogger(Settings.class);

    /** The ordinal of the console's own application.properties: above it, a value comes from the installation. */
    static final int BUILT_IN_ORDINAL = 250;

    public enum Layer {
        DEFAULT,
        SAVED,
        FIXED
    }

    /**
     * A setting as it applies now.
     *
     * @param value the value as text; for a secret "" (none) or "set", never the secret
     * @param fixedBy where the configuration fixes it (an environment variable or a file), for the page
     */
    public record Effective(SettingDef def, String value, Layer layer, String defaultValue, String fixedBy, Instant savedAt,
            String savedBy) {}

    private record View(long version, Map<String, Effective> settings, Map<String, String> secrets) {}

    @Inject
    SettingsStore store;

    @Inject
    SecretBox box;

    @Inject
    Config config;

    @Inject
    Event<SettingsChanged> changed;

    /** The installed modules: each switchable one gets its own switch. */
    @Inject
    @io.quarkus.arc.All
    java.util.List<io.radiusward.console.common.ConsoleModule> modules = java.util.List.of();

    private volatile java.util.Map<String, SettingDef> defs;

    private volatile View view = new View(-1, Map.of(), Map.of());

    @PostConstruct
    void load() {
        reload();
    }

    /** Every few seconds: has another replica saved? Then reload. */
    @Scheduled(every = "{console.settings.poll:5s}", identity = "settings-poll", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void poll() {
        try {
            if (store.version() != view.version()) {
                reload();
            }
        } catch (RuntimeException e) {
            LOG.warnf("checking the settings for changes: %s", e.getMessage());
        }
    }

    /** Reads every setting again; fires {@link SettingsChanged} with the keys that changed. */
    public synchronized void reload() {
        SettingsStore.Snapshot saved = store.read();
        SmallRyeConfig c = config.unwrap(SmallRyeConfig.class);
        Map<String, Effective> settings = new HashMap<>();
        Map<String, String> secrets = new HashMap<>();
        for (SettingDef def : defs().values()) {
            ConfigValue cv = c.getConfigValue(def.key());
            boolean fromConfig = cv != null && cv.getRawValue() != null;
            boolean fixed = fromConfig && cv.getSourceOrdinal() > BUILT_IN_ORDINAL;
            String builtIn = fromConfig && !fixed ? cv.getValue() : def.defaultValue();
            SettingsStore.Row row = saved.rows().get(def.key());
            Effective e;
            String secret = null;
            if (fixed) {
                e = new Effective(def, def.kind() == SettingDef.Kind.SECRET ? set(cv.getValue()) : cv.getValue(), Layer.FIXED,
                        builtIn, fixedBy(def.key(), cv), null, null);
                secret = cv.getValue();
            } else if (row != null) {
                String value = row.value();
                if (def.kind() == SettingDef.Kind.SECRET) {
                    secret = open(row);
                    value = set(secret);
                }
                e = new Effective(def, value, Layer.SAVED, builtIn, null, row.updatedAt(), row.updatedBy());
            } else {
                e = new Effective(def, def.kind() == SettingDef.Kind.SECRET ? set(builtIn) : builtIn, Layer.DEFAULT, builtIn,
                        null, null, null);
                secret = builtIn;
            }
            settings.put(def.key(), e);
            if (def.kind() == SettingDef.Kind.SECRET && secret != null && !secret.isEmpty()) {
                secrets.put(def.key(), secret);
            }
        }
        View before = view;
        view = new View(saved.version(), Map.copyOf(settings), Map.copyOf(secrets));
        if (before.version() >= 0) {
            Set<String> keys = new HashSet<>();
            for (Map.Entry<String, Effective> e : settings.entrySet()) {
                Effective old = before.settings().get(e.getKey());
                if (old == null || !Objects.equals(old.value(), e.getValue().value())
                        || !Objects.equals(before.secrets().get(e.getKey()), secrets.get(e.getKey()))) {
                    keys.add(e.getKey());
                }
            }
            if (!keys.isEmpty()) {
                changed.fire(new SettingsChanged(Set.copyOf(keys)));
            }
        }
    }

    private String open(SettingsStore.Row row) {
        try {
            return new String(box.open(row.sealed(), row.keyId()), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            LOG.errorf("the saved setting %s can't be opened with this console's secrets key (%s); it counts as not set",
                    row.key(), e.getMessage());
            return null;
        }
    }

    private static String set(String secret) {
        return secret == null || secret.isEmpty() ? "" : "set";
    }

    /**
     * Where the configuration fixes a key, as the page names it: the X_FILE variable, the config file, a system
     * property, the .env file, or else the environment variable (the usual way, also the best hint for anything else).
     */
    static String fixedBy(String key, ConfigValue cv) {
        String env = key.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
        String source = cv.getSourceName() == null ? "" : cv.getSourceName();
        if (source.contains("_FILE") || source.contains("*_FILE")) {
            return env + "_FILE";
        }
        if (source.contains("config/application.properties")) {
            return "config/application.properties";
        }
        if (source.contains("SysPropConfigSource")) {
            return "-D" + key;
        }
        if (source.endsWith(".env") || source.contains(".env]")) {
            return ".env";
        }
        return env;
    }

    /**
     * The effective plain value of {@code key} outside Quarkus (the admin tool): fixed by the configuration, else saved,
     * else the built-in value, else the definition's default. Secrets are not resolved here.
     */
    public static String resolve(SmallRyeConfig config, Map<String, SettingsStore.Row> saved, String key) {
        SettingDef def = SettingsRegistry.get(key);
        ConfigValue cv = config.getConfigValue(key);
        boolean fromConfig = cv != null && cv.getRawValue() != null;
        if (fromConfig && cv.getSourceOrdinal() > BUILT_IN_ORDINAL) {
            return cv.getValue();
        }
        SettingsStore.Row row = saved.get(key);
        if (row != null && row.value() != null) {
            return row.value();
        }
        return fromConfig ? cv.getValue() : def.defaultValue();
    }

    /** Every setting: the registry's, and one switch per switchable module (applied at start). */
    public java.util.Map<String, SettingDef> defs() {
        java.util.Map<String, SettingDef> d = defs;
        if (d == null) {
            d = new java.util.LinkedHashMap<>();
            for (SettingDef def : SettingsRegistry.all()) {
                d.put(def.key(), def);
            }
            for (io.radiusward.console.common.ConsoleModule m : modules) {
                if (m.switchable()) {
                    String key = SettingsRegistry.MODULE_PREFIX + m.id() + SettingsRegistry.MODULE_SUFFIX;
                    d.put(key, new SettingDef(key, SettingDef.Kind.BOOL, "true", 0, 0, java.util.Set.of(), true, (a, b) -> false));
                }
            }
            defs = d = java.util.Collections.unmodifiableMap(d);
        }
        return d;
    }

    public java.util.Optional<SettingDef> def(String key) {
        return java.util.Optional.ofNullable(defs().get(key));
    }

    public long version() {
        return view.version();
    }

    public Effective effective(String key) {
        Effective e = view.settings().get(key);
        if (e == null) {
            throw new IllegalArgumentException("no setting " + key);
        }
        return e;
    }

    public String text(String key) {
        return effective(key).value();
    }

    public int integer(String key) {
        return Integer.parseInt(text(key).strip());
    }

    public boolean bool(String key) {
        return Boolean.parseBoolean(text(key).strip());
    }

    public Duration duration(String key) {
        return SettingDef.parseDuration(text(key));
    }

    public Set<String> roles(String key) {
        return SettingDef.roles(text(key));
    }

    /** A secret's value, for the code that uses it; never shown. */
    public Optional<String> secret(String key) {
        return Optional.ofNullable(view.secrets().get(key));
    }
}
