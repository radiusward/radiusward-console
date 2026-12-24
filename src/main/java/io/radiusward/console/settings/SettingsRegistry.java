/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Every setting the Settings page edits (ST1: sign-in and security, the mail server). The page, the save and every
 * consumer use these definitions; a key not listed here is configuration only.
 */
public final class SettingsRegistry {

    public static final String IDLE = "console.session.idle-timeout";
    public static final String MAX_AGE = "console.session.max-age";
    public static final String CODES_FOR = "console.codes.required-for";
    public static final String MIN_LENGTH = "console.password.min-length";
    public static final String BCRYPT = "console.password.bcrypt-cost";
    public static final String LOCK_FOR = "console.login.lock-for";
    public static final String LOCK_AFTER = "console.login.lock-after";
    public static final String RESET = "console.password-reset.enabled";
    public static final String RESET_ROLES = "console.password-reset.roles";
    public static final String RESET_VALID = "console.password-reset.link-valid";
    public static final String MAIL_HOST = "console.mail.host";
    public static final String MAIL_PORT = "console.mail.port";
    public static final String MAIL_SECURITY = "console.mail.security";
    public static final String MAIL_USER = "console.mail.username";
    public static final String MAIL_PASSWORD = "console.mail.password";
    public static final String MAIL_FROM = "console.mail.from";
    public static final String PUBLIC_URL = "console.public-url";
    public static final String AUDIT_KEEP = "console.audit.keep";
    public static final String SSO = "console.sso.enabled";
    public static final String SSO_LABEL = "console.sso.label";
    public static final String SSO_ISSUER = "console.sso.issuer";
    public static final String SSO_CLIENT = "console.sso.client-id";
    public static final String SSO_SECRET = "console.sso.client-secret";
    public static final String SSO_ROLES_CLAIM = "console.sso.roles-claim";
    public static final String SSO_ADMIN = "console.sso.role.admin";
    public static final String SSO_OPERATOR = "console.sso.role.operator";
    public static final String SSO_VIEWER = "console.sso.role.viewer";
    public static final String SSO_PASSWORDS = "console.sso.passwords";
    /** Not on the page: the fingerprint of the sign-in settings a test sign-in worked with (switching on needs it). */
    public static final String SSO_TESTED = "console.sso.tested";
    /** Module switches: {@code console.modules.<id>.enabled}, one per switchable module, applied at start. */
    public static final String MODULE_PREFIX = "console.modules.";
    public static final String MODULE_SUFFIX = ".enabled";

    /** Roles a reset by e-mail may be for: never admin (a stolen mailbox must not open an admin account). */
    public static final Set<String> RESET_ROLE_CHOICES = Set.of("viewer", "operator");

    private static final Map<String, SettingDef> DEFS = new LinkedHashMap<>();

    static {
        add(SettingDef.duration(IDLE, "15M", Duration.ofMinutes(1), Duration.ofHours(8), (a, b) -> longer(b, a)));
        add(SettingDef.duration(MAX_AGE, "12H", Duration.ofMinutes(15), Duration.ofDays(7), (a, b) -> longer(b, a)));
        add(SettingDef.roles(CODES_FOR, "none", Set.of("admin", "operator", "viewer"),
                (a, b) -> !SettingDef.roles(b).containsAll(SettingDef.roles(a))));
        add(SettingDef.integer(MIN_LENGTH, "12", 12, 64, (a, b) -> Long.parseLong(b) < Long.parseLong(a)));
        add(SettingDef.integer(BCRYPT, "12", 10, 14, (a, b) -> Long.parseLong(b) < Long.parseLong(a)));
        add(SettingDef.duration(LOCK_FOR, "15M", Duration.ofMinutes(1), Duration.ofHours(24), (a, b) -> longer(a, b)));
        add(SettingDef.integer(LOCK_AFTER, "5", 3, 20, (a, b) -> Long.parseLong(b) > Long.parseLong(a)));
        add(SettingDef.bool(RESET, "false", (a, b) -> a.equals("false") && b.equals("true")));
        add(SettingDef.roles(RESET_ROLES, "viewer,operator", RESET_ROLE_CHOICES,
                (a, b) -> !SettingDef.roles(a).containsAll(SettingDef.roles(b))));
        add(SettingDef.duration(RESET_VALID, "30M", Duration.ofMinutes(5), Duration.ofHours(24), (a, b) -> longer(b, a)));
        add(SettingDef.text(MAIL_HOST, "", 253));
        add(SettingDef.integer(MAIL_PORT, "587", 1, 65_535, (a, b) -> false));
        add(new SettingDef(MAIL_SECURITY, SettingDef.Kind.CHOICE, "starttls", 0, 0, Set.of("starttls", "tls", "none"), false,
                (a, b) -> !a.equals("none") && b.equals("none")));
        add(SettingDef.text(MAIL_USER, "", 254));
        add(SettingDef.secret(MAIL_PASSWORD));
        add(SettingDef.text(MAIL_FROM, "", 320));
        add(SettingDef.text(PUBLIC_URL, "", 2048));
        // shorter: the next nightly clean-up removes entries for good, so it asks for the password like a weakening
        add(SettingDef.duration(AUDIT_KEEP, "400D", Duration.ofDays(30), Duration.ofDays(3650), (a, b) -> longer(a, b)));
        // single sign-on: who may sign in, and through whom, changes with any of these, so each change asks for the password
        add(SettingDef.bool(SSO, "false", (a, b) -> true));
        add(SettingDef.text(SSO_LABEL, "Keycloak", 40));
        add(new SettingDef(SSO_ISSUER, SettingDef.Kind.TEXT, "", 0, 2048, Set.of(), false, (a, b) -> true));
        add(new SettingDef(SSO_CLIENT, SettingDef.Kind.TEXT, "", 0, 255, Set.of(), false, (a, b) -> true));
        add(SettingDef.secret(SSO_SECRET));
        add(new SettingDef(SSO_ROLES_CLAIM, SettingDef.Kind.TEXT, "realm_access.roles", 0, 255, Set.of(), false, (a, b) -> true));
        add(new SettingDef(SSO_ADMIN, SettingDef.Kind.TEXT, "", 0, 1024, Set.of(), false, (a, b) -> true));
        add(new SettingDef(SSO_OPERATOR, SettingDef.Kind.TEXT, "", 0, 1024, Set.of(), false, (a, b) -> true));
        add(new SettingDef(SSO_VIEWER, SettingDef.Kind.TEXT, "", 0, 1024, Set.of(), false, (a, b) -> true));
        add(new SettingDef(SSO_PASSWORDS, SettingDef.Kind.CHOICE, "admins", 0, 0, Set.of("admins", "everyone"), false,
                (a, b) -> a.equals("admins") && b.equals("everyone")));
        add(SettingDef.text(SSO_TESTED, "", 64));
    }

    private SettingsRegistry() {}

    private static void add(SettingDef def) {
        DEFS.put(def.key(), def);
    }

    private static boolean longer(String a, String b) {
        return SettingDef.parseDuration(a).compareTo(SettingDef.parseDuration(b)) > 0;
    }

    public static List<SettingDef> all() {
        return List.copyOf(DEFS.values());
    }

    public static Optional<SettingDef> find(String key) {
        return Optional.ofNullable(DEFS.get(key));
    }

    public static SettingDef get(String key) {
        return find(key).orElseThrow(() -> new IllegalArgumentException("no setting " + key));
    }
}
