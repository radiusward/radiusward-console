/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.MemoryAuditLog;
import io.radiusward.console.codes.SecretBox;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SettingsServiceTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final MemorySettingsStore store = new MemorySettingsStore();
    private final MemoryAuditLog audit = new MemoryAuditLog();

    private Settings settings(Map<String, String> installed) {
        return SettingsTestSupport.settings(store, Map.of("console.session.idle-timeout", "15M"), installed);
    }

    private SettingsService service(Settings s) {
        SettingsService svc = new SettingsService();
        svc.settings = s;
        svc.store = store;
        svc.box = s.box;
        svc.audit = audit;
        return svc;
    }

    @Test
    void threeLayersDefaultSavedFixedAndFixedWinsAndIsNeverWritten() {
        Settings s = settings(Map.of("console.login.lock-after", "7"));
        assertEquals(Settings.Layer.DEFAULT, s.effective(SettingsRegistry.IDLE).layer());
        assertEquals(Duration.ofMinutes(15), s.duration(SettingsRegistry.IDLE));
        assertEquals(Settings.Layer.FIXED, s.effective(SettingsRegistry.LOCK_AFTER).layer());
        assertEquals("CONSOLE_LOGIN_LOCK_AFTER", s.effective(SettingsRegistry.LOCK_AFTER).fixedBy());

        SettingsService.Outcome o = service(s).save(Map.of(SettingsRegistry.IDLE, "10m", SettingsRegistry.LOCK_AFTER, "3"),
                s.version(), false, "ada", "10.8.0.11", t0);
        SettingsService.Outcome.Saved saved = assertInstanceOf(SettingsService.Outcome.Saved.class, o);
        assertEquals(List.of(SettingsRegistry.IDLE), saved.changes().stream().map(SettingsService.Change::key).toList(),
                "the fixed one is ignored");
        assertEquals(Duration.ofMinutes(10), s.duration(SettingsRegistry.IDLE));
        assertEquals(Settings.Layer.SAVED, s.effective(SettingsRegistry.IDLE).layer());
        assertEquals("10M", store.read().rows().get(SettingsRegistry.IDLE).value(), "stored in its short form");
        assertEquals(7, s.integer(SettingsRegistry.LOCK_AFTER));
        assertFalse(store.read().rows().containsKey(SettingsRegistry.LOCK_AFTER));
        AuditEntry e = audit.recent(1).getFirst();
        assertEquals("Changed session ends when unused: 15 min → 10 min", e.sentence());
        assertEquals("Settings", e.area());
        assertEquals(AuditEntry.Kind.CHANGE, e.kind());

        assertInstanceOf(SettingsService.Outcome.ConfirmFirst.class,
                service(s).save(Map.of(SettingsRegistry.IDLE, "15M"), s.version(), false, "ada", null, t0),
                "back to 15 min is longer sessions again: it asks for the password");
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(s).save(Map.of(SettingsRegistry.IDLE, "15M"), s.version(), true, "ada", null, t0));
        assertFalse(store.read().rows().containsKey(SettingsRegistry.IDLE), "back at the default: no row");
        assertEquals(Settings.Layer.DEFAULT, s.effective(SettingsRegistry.IDLE).layer());
    }

    @Test
    void badValuesAreNamedAndNothingIsSaved() {
        Settings s = settings(Map.of());
        SettingsService.Outcome o = service(s).save(Map.of(SettingsRegistry.BCRYPT, "20", SettingsRegistry.IDLE, "soon",
                SettingsRegistry.MIN_LENGTH, "13"), s.version(), true, "ada", null, t0);
        Map<String, String> problems = assertInstanceOf(SettingsService.Outcome.Invalid.class, o).problems();
        assertEquals("between 10 and 14", problems.get(SettingsRegistry.BCRYPT));
        assertEquals("a time like 15M, 12H or 7D", problems.get(SettingsRegistry.IDLE));
        assertEquals(0, store.version(), "nothing saved, not even the good one");
        assertInstanceOf(SettingsService.Outcome.Unchanged.class,
                service(s).save(Map.of(SettingsRegistry.IDLE, "PT15M"), s.version(), false, "ada", null, t0), "15M either way");
    }

    @Test
    void weakeningSecurityNeedsThePasswordAndIsRecordedAsSecurity() {
        Settings s = settings(Map.of());
        SettingsService svc = service(s);
        SettingsService.Outcome o = svc.save(Map.of(SettingsRegistry.BCRYPT, "10", SettingsRegistry.IDLE, "1H"), s.version(), false,
                "ada", null, t0);
        List<SettingsService.Change> weakening = assertInstanceOf(SettingsService.Outcome.ConfirmFirst.class, o).weakening();
        assertEquals(2, weakening.size());
        assertEquals(0, store.version());
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.BCRYPT, "10", SettingsRegistry.IDLE, "1H"), s.version(), true, "ada", null, t0));
        assertTrue(audit.recent(2).stream().allMatch(e -> e.kind() == AuditEntry.Kind.SECURITY));
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.BCRYPT, "13"), s.version(), false, "ada", null, t0), "stronger: no password");
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.CODES_FOR, "admin"), s.version(), false, "ada", null, t0), "more roles: no password");
        assertInstanceOf(SettingsService.Outcome.ConfirmFirst.class,
                svc.save(Map.of(SettingsRegistry.CODES_FOR, "none"), s.version(), false, "ada", null, t0), "fewer roles weakens");
    }

    @Test
    void aResetByEmailNeedsTheMailServerAndTheConsolesAddressAndNeverAdmins() {
        Settings s = settings(Map.of());
        SettingsService svc = service(s);
        Map<String, String> problems = assertInstanceOf(SettingsService.Outcome.Invalid.class,
                svc.save(Map.of(SettingsRegistry.RESET, "true"), s.version(), true, "ada", null, t0)).problems();
        assertTrue(problems.containsKey(SettingsRegistry.PUBLIC_URL) && problems.containsKey(SettingsRegistry.MAIL_HOST)
                && problems.containsKey(SettingsRegistry.MAIL_FROM), problems.toString());
        assertTrue(assertInstanceOf(SettingsService.Outcome.Invalid.class,
                svc.save(Map.of(SettingsRegistry.RESET_ROLES, "viewer,admin"), s.version(), true, "ada", null, t0)).problems()
                .get(SettingsRegistry.RESET_ROLES).contains("only"));
        assertInstanceOf(SettingsService.Outcome.Saved.class, svc.save(Map.of(SettingsRegistry.RESET, "true",
                SettingsRegistry.PUBLIC_URL, "https://console.example.org", SettingsRegistry.MAIL_HOST, "smtp.example.org",
                SettingsRegistry.MAIL_FROM, "console@example.org"), s.version(), true, "ada", null, t0));
        assertTrue(s.bool(SettingsRegistry.RESET));
    }

    @Test
    void aSecretIsSealedNeverShownAndOnlyChangedInTheAuditLog() {
        Settings s = settings(Map.of());
        assertEquals("", s.text(SettingsRegistry.MAIL_PASSWORD));
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(s).save(Map.of(SettingsRegistry.MAIL_PASSWORD, "hunter2-mail"), s.version(), false, "ada", null, t0));
        assertEquals("set", s.text(SettingsRegistry.MAIL_PASSWORD), "the page sees only set");
        assertEquals("hunter2-mail", s.secret(SettingsRegistry.MAIL_PASSWORD).orElseThrow(), "the mail client gets it");
        SettingsStore.Row row = store.read().rows().get(SettingsRegistry.MAIL_PASSWORD);
        assertEquals(null, row.value());
        assertFalse(new String(row.sealed(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("hunter2"));
        AuditEntry e = audit.recent(1).getFirst();
        assertEquals("Changed mail server password: not set → changed", e.sentence());
        assertFalse(e.details().toString().contains("hunter2"));
        assertInstanceOf(SettingsService.Outcome.Unchanged.class,
                service(s).save(Map.of(SettingsRegistry.MAIL_PASSWORD, ""), s.version(), false, "ada", null, t0), "empty keeps it");
    }

    @Test
    void anOutdatedPageIsRefusedAndAnotherReplicaSeesASaveAtItsNextCheck() {
        Settings mine = settings(Map.of());
        Settings theirs = settings(Map.of());
        long page = mine.version();
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(theirs).save(Map.of(SettingsRegistry.LOCK_FOR, "30M"), theirs.version(), false, "vera", null, t0));
        assertInstanceOf(SettingsService.Outcome.Conflict.class,
                service(mine).save(Map.of(SettingsRegistry.LOCK_FOR, "20M"), page, false, "ada", null, t0));
        assertEquals(Duration.ofMinutes(30), mine.duration(SettingsRegistry.LOCK_FOR), "the refusal reloaded it");
        theirs.reload();
        Settings third = settings(Map.of());
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(third).save(Map.of(SettingsRegistry.LOCK_FOR, "45M"), third.version(), false, "otto", null, t0));
        assertEquals(Duration.ofMinutes(30), mine.duration(SettingsRegistry.LOCK_FOR), "not yet: until its check");
        mine.poll();
        assertEquals(Duration.ofMinutes(45), mine.duration(SettingsRegistry.LOCK_FOR), "the poll saw the new version");
        assertTrue(((SettingsTestSupport.Recorded) mine.changed).fired.stream().anyMatch(e -> e.keys().contains(SettingsRegistry.LOCK_FOR)),
                "and told the console which settings changed");
    }

    @Test
    void everySettingHasAValidDefaultAndALabel() {
        for (SettingDef def : SettingsRegistry.all()) {
            if (def.kind() != SettingDef.Kind.SECRET && def.kind() != SettingDef.Kind.TEXT) {
                assertEquals(null, def.problemWith(def.defaultValue()), def.key());
            }
            assertFalse(SettingsLabels.label(def.key()).equals(def.key()), "a label for " + def.key());
        }
        assertEquals(new SecretBox(new byte[32]).keyId(), new SecretBox(new byte[32]).keyId());
    }

    @Test
    void shorterAuditRetentionAsksForThePasswordAndSaysHowManyEntriesGo() {
        Settings s = settings(Map.of());
        for (int days : new int[] {10, 50, 100, 200}) {
            audit.record(new AuditEntry(t0.minus(Duration.ofDays(days)), "ada", null, AuditEntry.Kind.CHANGE, "Team", null, null, null,
                    "old " + days, Map.of()));
        }
        SettingsService.Outcome o = service(s).save(Map.of(SettingsRegistry.AUDIT_KEEP, "60D"), s.version(), false, "ada", null, t0);
        SettingsService.Change c = assertInstanceOf(SettingsService.Outcome.ConfirmFirst.class, o).weakening().getFirst();
        assertEquals("audit log kept for", c.label());
        assertEquals("400 days → 60 days", c.before() + " → " + c.after());
        assertEquals("the next nightly clean-up removes 2 audit entries for good", c.consequence(), "100 and 200 days old");
        assertEquals("no entry is that old yet: the next nightly clean-up removes none", assertInstanceOf(
                SettingsService.Outcome.ConfirmFirst.class, service(s).save(Map.of(SettingsRegistry.AUDIT_KEEP, "300D"), s.version(), false,
                        "ada", null, t0)).weakening().getFirst().consequence());
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(s).save(Map.of(SettingsRegistry.AUDIT_KEEP, "500D"), s.version(), false, "ada", null, t0), "longer: no password");
        assertEquals("between 30 days and 3650 days", assertInstanceOf(SettingsService.Outcome.Invalid.class,
                service(s).save(Map.of(SettingsRegistry.AUDIT_KEEP, "7D"), s.version(), true, "ada", null, t0)).problems()
                .get(SettingsRegistry.AUDIT_KEEP));
    }

    @Test
    void eachSwitchableModuleGetsASwitchAndCoreModulesNone() {
        Settings s = new Settings();
        s.store = store;
        s.box = new SecretBox(new byte[32]);
        s.config = new io.smallrye.config.SmallRyeConfigBuilder().build();
        s.changed = new SettingsTestSupport.Recorded();
        s.modules = List.of(module("analytics", true), module("team", false));
        s.load();
        assertTrue(s.def("console.modules.analytics.enabled").isPresent());
        assertFalse(s.def("console.modules.team.enabled").isPresent(), "core: always on, no switch");
        assertTrue(s.bool("console.modules.analytics.enabled"), "on by default");
        assertEquals("module analytics", SettingsLabels.label("console.modules.analytics.enabled"));
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                service(s).save(Map.of("console.modules.analytics.enabled", "false"), s.version(), false, "ada", null, t0));
        SettingsModuleSwitches switches = new SettingsModuleSwitches();
        switches.settings = s;
        assertEquals(java.util.Optional.of(false), switches.enabled("analytics"));
        assertEquals(java.util.Optional.empty(), switches.enabled("team"));
    }

    private static io.radiusward.console.common.ConsoleModule module(String id, boolean switchable) {
        return new io.radiusward.console.common.ConsoleModule() {
            public String id() { return id; }
            public String label() { return id; }
            public String path() { return "/" + id; }
            public String role() { return "viewer"; }
            public boolean switchable() { return switchable; }
        };
    }

    @Test
    void signOnTurnsOnOnlyWithSettingsATestSignInWorkedWith() {
        Settings s = settings(Map.of());
        SettingsService svc = service(s);
        Map<String, String> provider = Map.of(SettingsRegistry.SSO_ISSUER, "https://sso.example.org/realms/harbour",
                SettingsRegistry.SSO_CLIENT, "radiusward-console", SettingsRegistry.SSO_SECRET, "client-secret",
                SettingsRegistry.SSO_ADMIN, "radius-admins");
        assertInstanceOf(SettingsService.Outcome.Saved.class, svc.save(provider, s.version(), true, "ada", null, t0));
        Map<String, String> problems = assertInstanceOf(SettingsService.Outcome.Invalid.class,
                svc.save(Map.of(SettingsRegistry.SSO, "true"), s.version(), true, "ada", null, t0)).problems();
        assertTrue(problems.get(SettingsRegistry.SSO).startsWith("turning it on needs a test sign-in"), problems.toString());

        io.radiusward.console.sso.SsoConfig sso = io.radiusward.console.sso.SsoConfig.of(s);
        assertFalse(sso.tested());
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.SSO_TESTED, sso.fingerprint()), s.version(), true, "ada", null, t0));
        assertTrue(sso.tested());
        assertInstanceOf(SettingsService.Outcome.ConfirmFirst.class,
                svc.save(Map.of(SettingsRegistry.SSO, "true"), s.version(), false, "ada", null, t0), "who may sign in changes: the password");
        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.SSO, "true"), s.version(), true, "ada", null, t0));
        assertTrue(sso.enabled());

        assertInstanceOf(SettingsService.Outcome.Saved.class,
                svc.save(Map.of(SettingsRegistry.SSO_ADMIN, "radius-admins,ops"), s.version(), true, "ada", null, t0),
                "while on, a change is allowed (admins keep their passwords), but untested");
        assertFalse(sso.tested());
        assertEquals("admin", sso.consoleRole(java.util.Set.of("ops", "radius-viewers")));
        assertEquals(null, sso.consoleRole(java.util.Set.of("guests")));
        assertTrue(sso.passwordAllowed("admin"));
        assertFalse(sso.passwordAllowed("operator"), "admins only by default while it is on");
    }

    @Test
    void aProviderNameLikeAnAddressGivesItsPartBeforeTheAt() {
        assertEquals("carla", io.radiusward.console.sso.SsoSignIn.consoleName("Carla@Example.COM"));
        assertEquals("o.reyes", io.radiusward.console.sso.SsoSignIn.consoleName(" o.reyes "));
        assertEquals("", io.radiusward.console.sso.SsoSignIn.consoleName(null));
    }
}
