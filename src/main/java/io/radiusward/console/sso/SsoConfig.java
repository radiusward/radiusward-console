/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Single sign-on through Keycloak or another OpenID Connect provider, as Settings say now: the provider, the role
 * mapping, who still signs in with a console password, and the fingerprint of the settings a test sign-in worked with.
 */
@ApplicationScoped
public class SsoConfig {

    @Inject
    Settings settings;

    /** Outside CDI (tests, tools): over these settings. */
    public static SsoConfig of(Settings settings) {
        SsoConfig c = new SsoConfig();
        c.settings = settings;
        return c;
    }

    public boolean enabled() {
        return settings.bool(SettingsRegistry.SSO);
    }

    public String label() {
        return settings.text(SettingsRegistry.SSO_LABEL);
    }

    public String issuer() {
        return settings.text(SettingsRegistry.SSO_ISSUER).strip();
    }

    public String clientId() {
        return settings.text(SettingsRegistry.SSO_CLIENT).strip();
    }

    public String secret() {
        return settings.secret(SettingsRegistry.SSO_SECRET).orElse("");
    }

    public String rolesClaim() {
        return settings.text(SettingsRegistry.SSO_ROLES_CLAIM).strip();
    }

    /** Whether the provider is set up enough to try (a test sign-in needs no more). */
    public boolean configured() {
        return !issuer().isEmpty() && !clientId().isEmpty();
    }

    /** The console role for the provider's roles: the highest one mapped, or {@code null} for none. */
    public String consoleRole(Set<String> providerRoles) {
        for (String[] r : new String[][] {
            {"admin", SettingsRegistry.SSO_ADMIN}, {"operator", SettingsRegistry.SSO_OPERATOR}, {"viewer", SettingsRegistry.SSO_VIEWER}
        }) {
            for (String mapped : list(settings.text(r[1]))) {
                if (providerRoles.contains(mapped)) {
                    return r[0];
                }
            }
        }
        return null;
    }

    /** Whether a console account of {@code role} may still sign in with its password while sign-on is on. */
    public boolean passwordAllowed(String role) {
        return !enabled() || "everyone".equals(settings.text(SettingsRegistry.SSO_PASSWORDS)) || "admin".equals(role);
    }

    /** The fingerprint of the sign-in settings as they are now. */
    public String fingerprint() {
        return fingerprint(Map.of(SettingsRegistry.SSO_ISSUER, issuer(), SettingsRegistry.SSO_CLIENT, clientId(),
                SettingsRegistry.SSO_SECRET, secret(), SettingsRegistry.SSO_ROLES_CLAIM, rolesClaim(),
                SettingsRegistry.SSO_ADMIN, settings.text(SettingsRegistry.SSO_ADMIN),
                SettingsRegistry.SSO_OPERATOR, settings.text(SettingsRegistry.SSO_OPERATOR),
                SettingsRegistry.SSO_VIEWER, settings.text(SettingsRegistry.SSO_VIEWER)));
    }

    /** Whether a test sign-in worked with exactly these settings. */
    public boolean tested() {
        return configured() && fingerprint().equals(settings.text(SettingsRegistry.SSO_TESTED));
    }

    /** SHA-256 over the settings a sign-in depends on (the secret included, never stored itself). */
    public static String fingerprint(Map<String, String> values) {
        StringBuilder all = new StringBuilder();
        for (String key : new String[] {
            SettingsRegistry.SSO_ISSUER, SettingsRegistry.SSO_CLIENT, SettingsRegistry.SSO_SECRET, SettingsRegistry.SSO_ROLES_CLAIM,
            SettingsRegistry.SSO_ADMIN, SettingsRegistry.SSO_OPERATOR, SettingsRegistry.SSO_VIEWER
        }) {
            String v = values.getOrDefault(key, "");
            all.append(v.length()).append(':').append(v).append('|');
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(all.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is a required JDK algorithm", e);
        }
    }

    static Set<String> list(String text) {
        Set<String> out = new LinkedHashSet<>();
        Arrays.stream((text == null ? "" : text).split(",")).map(String::strip).filter(s -> !s.isEmpty()).forEach(out::add);
        return out;
    }
}
