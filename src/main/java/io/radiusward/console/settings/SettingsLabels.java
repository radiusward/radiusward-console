/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.util.Map;

/** How the page, the confirm panel and the audit log name each setting. */
public final class SettingsLabels {

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry(SettingsRegistry.IDLE, "session ends when unused"),
            Map.entry(SettingsRegistry.MAX_AGE, "session ends at most after"),
            Map.entry(SettingsRegistry.CODES_FOR, "one-time code required for"),
            Map.entry(SettingsRegistry.MIN_LENGTH, "shortest password"),
            Map.entry(SettingsRegistry.BCRYPT, "bcrypt cost"),
            Map.entry(SettingsRegistry.LOCK_FOR, "lock after wrong passwords"),
            Map.entry(SettingsRegistry.LOCK_AFTER, "wrong passwords before the lock"),
            Map.entry(SettingsRegistry.RESET, "password reset by e-mail"),
            Map.entry(SettingsRegistry.RESET_ROLES, "password reset by e-mail for"),
            Map.entry(SettingsRegistry.RESET_VALID, "reset link valid for"),
            Map.entry(SettingsRegistry.MAIL_HOST, "mail server"),
            Map.entry(SettingsRegistry.MAIL_PORT, "mail server port"),
            Map.entry(SettingsRegistry.MAIL_SECURITY, "mail server security"),
            Map.entry(SettingsRegistry.MAIL_USER, "mail server login"),
            Map.entry(SettingsRegistry.MAIL_PASSWORD, "mail server password"),
            Map.entry(SettingsRegistry.MAIL_FROM, "mail From address"),
            Map.entry(SettingsRegistry.PUBLIC_URL, "console address in mails"),
            Map.entry(SettingsRegistry.AUDIT_KEEP, "audit log kept for"),
            Map.entry(SettingsRegistry.SSO, "sign-in with the provider"),
            Map.entry(SettingsRegistry.SSO_LABEL, "provider's name on the login page"),
            Map.entry(SettingsRegistry.SSO_ISSUER, "provider's issuer"),
            Map.entry(SettingsRegistry.SSO_CLIENT, "provider's client"),
            Map.entry(SettingsRegistry.SSO_SECRET, "provider's client secret"),
            Map.entry(SettingsRegistry.SSO_ROLES_CLAIM, "roles from the claim"),
            Map.entry(SettingsRegistry.SSO_ADMIN, "provider roles for admin"),
            Map.entry(SettingsRegistry.SSO_OPERATOR, "provider roles for operator"),
            Map.entry(SettingsRegistry.SSO_VIEWER, "provider roles for viewer"),
            Map.entry(SettingsRegistry.SSO_PASSWORDS, "console passwords for"),
            Map.entry(SettingsRegistry.SSO_TESTED, "tested sign-in"));

    private SettingsLabels() {}

    public static String label(String key) {
        if (key.startsWith(SettingsRegistry.MODULE_PREFIX) && key.endsWith(SettingsRegistry.MODULE_SUFFIX)) {
            return "module " + key.substring(SettingsRegistry.MODULE_PREFIX.length(), key.length() - SettingsRegistry.MODULE_SUFFIX.length());
        }
        return LABELS.getOrDefault(key, key);
    }
}
