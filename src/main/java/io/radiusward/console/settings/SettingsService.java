/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.codes.SecretBox;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Saving the Settings page: every value checked against its definition and against the others, compared with what
 * applies now, then written in one step with one audit entry per change. A change that weakens sign-in security
 * needs the password confirmed first; a save made from an older page than the settings now is refused, so nobody
 * overwrites another admin's change unseen.
 */
@ApplicationScoped
public class SettingsService {

    public static final String AREA = "Settings";

    @Inject
    Settings settings;

    @Inject
    SettingsStore store;

    @Inject
    SecretBox box;

    @Inject
    AuditLog audit;

    /** One changed setting, in words; secrets show only "changed". */
    /** @param consequence what follows, in words, e.g. how many entries the next clean-up removes; may be empty */
    public record Change(String key, String label, String before, String after, boolean weakens, String consequence) {

        public Change(String key, String label, String before, String after, boolean weakens) {
            this(key, label, before, after, weakens, "");
        }
    }

    public sealed interface Outcome {
        record Saved(List<Change> changes) implements Outcome {}

        /** Nothing differs from what applies now. */
        record Unchanged() implements Outcome {}

        /** Per key, what is wrong; nothing was saved. */
        record Invalid(Map<String, String> problems) implements Outcome {}

        /** These changes weaken security: confirm the password, then save again. */
        record ConfirmFirst(List<Change> weakening) implements Outcome {}

        /** Another admin saved since this page was made. */
        record Conflict() implements Outcome {}
    }

    /**
     * Saves the typed values.
     *
     * @param typed key → value as typed, for the settings on the page; a secret only when replaced (non-empty)
     * @param pageVersion the settings version the page was made from
     * @param confirmed the password (and code) were confirmed for this save
     */
    public Outcome save(Map<String, String> typed, long pageVersion, boolean confirmed, String actor, String address, Instant now) {
        if (pageVersion != settings.version()) {
            settings.reload();
            if (pageVersion != settings.version()) {
                return new Outcome.Conflict();
            }
        }
        Map<String, String> problems = new LinkedHashMap<>();
        Map<String, String> next = new HashMap<>(); // the effective values after this save, for the checks across settings
        for (SettingDef def : settings.defs().values()) {
            next.put(def.key(), settings.text(def.key()));
        }
        Map<String, String> changedValues = new LinkedHashMap<>();
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<String, String> t : typed.entrySet()) {
            SettingDef def = settings.def(t.getKey()).orElse(null);
            if (def == null) {
                continue;
            }
            Settings.Effective now0 = settings.effective(def.key());
            if (now0.layer() == Settings.Layer.FIXED) {
                continue; // the configuration decides; the page shows it read-only
            }
            String value = normalize(def, t.getValue());
            if (def.kind() == SettingDef.Kind.SECRET && value.isEmpty()) {
                continue; // not replaced
            }
            String problem = def.problemWith(value);
            if (problem != null) {
                problems.put(def.key(), problem);
                continue;
            }
            if (def.kind() != SettingDef.Kind.SECRET && same(def, value, now0.value())) {
                continue;
            }
            if (def.kind() == SettingDef.Kind.SECRET && value.equals(settings.secret(def.key()).orElse(""))) {
                continue;
            }
            changedValues.put(def.key(), value);
            next.put(def.key(), def.kind() == SettingDef.Kind.SECRET ? "set" : value);
            boolean weakens = def.kind() != SettingDef.Kind.SECRET && def.weakens().test(normalize(def, now0.value()), value);
            changes.add(new Change(def.key(), SettingsLabels.label(def.key()),
                    def.kind() == SettingDef.Kind.SECRET ? (now0.value().isEmpty() ? "not set" : "set") : shown(def, now0.value()),
                    def.kind() == SettingDef.Kind.SECRET ? "changed" : shown(def, value), weakens, consequence(def, value, now)));
        }
        across(next, problems);
        if ("true".equals(next.get(SettingsRegistry.SSO)) && !settings.bool(SettingsRegistry.SSO)) {
            // turning sign-on on: only with settings a test sign-in worked with, so nobody is locked out by a typo
            String secret = changedValues.getOrDefault(SettingsRegistry.SSO_SECRET, settings.secret(SettingsRegistry.SSO_SECRET).orElse(""));
            Map<String, String> fp = new HashMap<>(next);
            fp.put(SettingsRegistry.SSO_SECRET, secret);
            String issuer = next.getOrDefault(SettingsRegistry.SSO_ISSUER, "");
            if (!httpsOrLocal(issuer)) {
                problems.putIfAbsent(SettingsRegistry.SSO_ISSUER, "the provider's address, https://… (http only for localhost)");
            } else if (next.getOrDefault(SettingsRegistry.SSO_CLIENT, "").isBlank()) {
                problems.putIfAbsent(SettingsRegistry.SSO_CLIENT, "the client the console is in the provider");
            } else if (!io.radiusward.console.sso.SsoConfig.fingerprint(fp).equals(next.get(SettingsRegistry.SSO_TESTED))) {
                problems.putIfAbsent(SettingsRegistry.SSO, "turning it on needs a test sign-in that worked with these settings:"
                        + " save them first, then use Test sign-in");
            }
        }
        if (!problems.isEmpty()) {
            return new Outcome.Invalid(problems);
        }
        if (changes.isEmpty()) {
            return new Outcome.Unchanged();
        }
        List<Change> weakening = changes.stream().filter(Change::weakens).toList();
        if (!weakening.isEmpty() && !confirmed) {
            return new Outcome.ConfirmFirst(weakening);
        }
        Map<String, SettingsStore.Row> upserts = new LinkedHashMap<>();
        Set<String> removals = new HashSet<>();
        for (Map.Entry<String, String> c : changedValues.entrySet()) {
            SettingDef def = settings.def(c.getKey()).orElseThrow();
            Settings.Effective e = settings.effective(def.key());
            if (def.kind() == SettingDef.Kind.SECRET) {
                upserts.put(def.key(), new SettingsStore.Row(def.key(), null, box.seal(c.getValue().getBytes(StandardCharsets.UTF_8)),
                        box.keyId(), now, actor));
            } else if (same(def, c.getValue(), e.defaultValue())) {
                removals.add(def.key()); // back to the default: no row
            } else {
                upserts.put(def.key(), new SettingsStore.Row(def.key(), c.getValue(), null, null, now, actor));
            }
        }
        try {
            store.save(pageVersion, upserts, removals, now);
        } catch (SettingsStore.Conflict e) {
            settings.reload();
            return new Outcome.Conflict();
        }
        for (Change c : changes) {
            audit.record(new AuditEntry(now, actor, address, c.weakens() ? AuditEntry.Kind.SECURITY : AuditEntry.Kind.CHANGE, AREA,
                    "setting", c.key(), null, "Changed " + c.label() + ": " + c.before() + " → " + c.after(),
                    Map.of("settingBefore", c.before(), "settingAfter", c.after())));
        }
        settings.reload();
        return new Outcome.Saved(changes);
    }

    /** What a change leads to beyond itself: a shorter audit retention removes entries at the next clean-up. */
    private String consequence(SettingDef def, String value, Instant now) {
        if (def.key().equals(SettingsRegistry.AUDIT_KEEP)) {
            long gone = audit.countBefore(now.minus(SettingDef.parseDuration(value)));
            if (gone == 0) {
                return "no entry is that old yet: the next nightly clean-up removes none";
            }
            return "the next nightly clean-up removes " + String.format(java.util.Locale.ENGLISH, "%,d", gone)
                    + (gone == 1 ? " audit entry" : " audit entries") + " for good";
        }
        return "";
    }

    /** Rules between settings: a reset by e-mail needs a mail server and the console's https address. */
    private static void across(Map<String, String> next, Map<String, String> problems) {
        if (!"true".equals(next.get(SettingsRegistry.RESET))) {
            return;
        }
        String url = next.getOrDefault(SettingsRegistry.PUBLIC_URL, "");
        if (!httpsOrLocal(url)) {
            problems.putIfAbsent(SettingsRegistry.PUBLIC_URL,
                    "reset links need the console's address, https://… (http only for localhost)");
        }
        if (next.getOrDefault(SettingsRegistry.MAIL_HOST, "").isBlank()) {
            problems.putIfAbsent(SettingsRegistry.MAIL_HOST, "reset links need a mail server");
        }
        if (next.getOrDefault(SettingsRegistry.MAIL_FROM, "").isBlank()) {
            problems.putIfAbsent(SettingsRegistry.MAIL_FROM, "reset links need a From address");
        }
    }

    /** {@code https://host…}, or {@code http://} for localhost only. */
    public static boolean httpsOrLocal(String url) {
        try {
            URI u = URI.create(url == null ? "" : url.strip());
            boolean local = "localhost".equals(u.getHost()) || "127.0.0.1".equals(u.getHost());
            return u.getHost() != null && ("https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && local));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The stored form of a typed value: trimmed; durations as 15M/12H/7D; role lists sorted, "none" when empty. */
    static String normalize(SettingDef def, String typed) {
        String v = typed == null ? "" : typed.strip();
        try {
            return switch (def.kind()) {
                case DURATION -> v.isEmpty() ? v : SettingDef.durationText(SettingDef.parseDuration(v));
                case ROLES -> {
                    List<String> roles = SettingDef.roles(v).stream().sorted().toList();
                    yield roles.isEmpty() ? "none" : String.join(",", roles);
                }
                case BOOL -> v.equalsIgnoreCase("true") || v.equals("on") ? "true" : v.isEmpty() || v.equalsIgnoreCase("false") ? "false" : v;
                default -> v;
            };
        } catch (RuntimeException e) {
            return v; // the definition's check names the problem
        }
    }

    public static boolean same(SettingDef def, String a, String b) {
        return normalize(def, a).equals(normalize(def, b));
    }

    /** A value as the audit log and the confirm panel show it. */
    public static String shown(SettingDef def, String value) {
        if (def.key().equals(SettingsRegistry.SSO_TESTED)) {
            return value == null || value.isBlank() ? "not tested" : "tested (" + value.strip().substring(0, Math.min(8, value.strip().length())) + ")";
        }
        String v = normalize(def, value);
        return switch (def.kind()) {
            case DURATION -> v.isEmpty() ? "—" : SettingDef.human(SettingDef.parseDuration(v).toSeconds());
            case BOOL -> "true".equals(v) ? "on" : "off";
            case ROLES -> "none".equals(v) ? "nobody" : v.replace(",", ", ");
            default -> v.isEmpty() ? "—" : v;
        };
    }
}
