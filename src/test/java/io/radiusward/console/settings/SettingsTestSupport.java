/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import io.radiusward.console.codes.SecretBox;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.event.Event;
import jakarta.enterprise.event.NotificationOptions;
import jakarta.enterprise.util.TypeLiteral;
import java.lang.annotation.Annotation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;

/** A {@link Settings} outside Quarkus: built-in values (ordinal 250, like the jar's) and installed ones (300, like the environment). */
public final class SettingsTestSupport {

    private SettingsTestSupport() {}

    public static Settings settings(SettingsStore store, Map<String, String> builtIn, Map<String, String> installed) {
        Settings s = new Settings();
        s.store = store;
        s.box = new SecretBox(new byte[32]);
        s.config = new SmallRyeConfigBuilder()
                .withSources(new PropertiesConfigSource(new HashMap<>(builtIn), "application.properties", Settings.BUILT_IN_ORDINAL))
                .withSources(new PropertiesConfigSource(new HashMap<>(installed), "EnvConfigSource", 300))
                .build();
        s.changed = new Recorded();
        s.load();
        return s;
    }

    /** The {@link SettingsChanged} events fired, outside CDI. */
    public static final class Recorded implements Event<SettingsChanged> {
        public final List<SettingsChanged> fired = new CopyOnWriteArrayList<>();

        @Override
        public void fire(SettingsChanged event) {
            fired.add(event);
        }

        @Override
        public <U extends SettingsChanged> CompletionStage<U> fireAsync(U event) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends SettingsChanged> CompletionStage<U> fireAsync(U event, NotificationOptions options) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Event<SettingsChanged> select(Annotation... qualifiers) {
            return this;
        }

        @Override
        public <U extends SettingsChanged> Event<U> select(Class<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <U extends SettingsChanged> Event<U> select(TypeLiteral<U> subtype, Annotation... qualifiers) {
            throw new UnsupportedOperationException();
        }
    }
}
