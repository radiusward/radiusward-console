/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What saving "Who may log in" changes, in words, before it is saved. */
class AuthChangesTest {

    private static final Map<String, String> OWN = Map.of(
            "accounting.port", "21813",
            "auth.port", "21812",
            "auth.stores", "local",
            "auth.store.local.type", "file",
            "auth.store.local.path", "/etc/radiusward/users",
            "auth.eap.methods", "peap,tls",
            "auth.pools", "rv-test-pool",
            "auth.pool.rv-test-pool.range", "10.9.0.10-10.9.0.20",
            "auth.counters", "daily",
            "auth.rules", "/etc/radiusward/rules/rv.rules");

    private static List<String> lines(List<AuthChanges.Change> changes) {
        return changes.stream().map(c -> c.kind() + ": " + c.text()).toList();
    }

    private static AuthForm form(Map<String, String> settings) {
        return AuthForm.of(settings, Set.of());
    }

    private static AuthForm defaults() {
        return new AuthForm(false, List.of(), List.of("md5"), "", "", "", "challenge", "6", "1s");
    }

    @Test
    void backToDefaultsListsAllItsOwnThatGoes() {
        assertEquals(List.of(
                        "removed: its own identity store local",
                        "removed: its IP pool rv-test-pool, 0 of 11 in use",
                        "removed: its usage counter daily",
                        "removed: its rules file /etc/radiusward/rules/rv.rules",
                        "removed: its own EAP (PEAP, TLS)",
                        "added: default's users can log in here, with default's identity stores and EAP",
                        "changed: a change to default's settings changes it too"),
                lines(AuthChanges.of(OWN, Set.of(), defaults(), Map.of("rv-test-pool", "0 of 11 in use"))));
    }

    @Test
    void settingsOfItsOwnShutDefaultsUsersOut() {
        List<String> l = lines(AuthChanges.of(Map.of("accounting.port", "21813"), Set.of(), form(OWN), Map.of()));
        assertTrue(l.contains("added: its own identity store local") && l.contains("added: its own EAP (PEAP, TLS)")
                && l.contains("removed: default's users can no longer log in here: only its own stores' users"), l.toString());
    }

    @Test
    void nothingChangesNothingListed() {
        assertEquals(List.of(), AuthChanges.of(OWN, Set.of(), form(OWN), Map.of()), "its own, as it is");
        assertEquals(List.of(), AuthChanges.of(Map.of("accounting.port", "1"), Set.of(), defaults(), Map.of()),
                "default's, as before");
    }

    @Test
    void itsOwnChangedStoreByStore() {
        Map<String, String> now = new java.util.HashMap<>(OWN);
        now.put("auth.stores", "staff,local");
        now.put("auth.store.staff.type", "file");
        now.put("auth.store.staff.path", "/etc/staff");
        now.put("auth.store.local.path", "/etc/radiusward/other-users");
        now.put("auth.eap.methods", "tls");
        now.put("auth.reject.delay", "0s");
        List<String> l = lines(AuthChanges.of(OWN, Set.of(), form(now), Map.of()));
        assertEquals(List.of("added: identity store staff", "changed: identity store local: path /etc/radiusward/users → /etc/radiusward/other-users",
                "changed: EAP: PEAP, TLS → TLS", "changed: the reject delay: 1s → 0s"), l);
        Map<String, String> fewer = new java.util.HashMap<>(OWN);
        fewer.put("auth.stores", "staff");
        fewer.put("auth.store.staff.type", "file");
        fewer.put("auth.store.staff.path", "/etc/staff");
        assertTrue(lines(AuthChanges.of(OWN, Set.of(), form(fewer), Map.of())).contains("removed: identity store local"));
        Map<String, String> two = new java.util.HashMap<>(now);
        AuthForm swapped = form(Map.of("auth.stores", "local,staff", "auth.store.staff.type", "file",
                "auth.store.staff.path", "/etc/staff", "auth.store.local.type", "file", "auth.store.local.path",
                "/etc/radiusward/other-users", "auth.eap.methods", "tls", "auth.reject.delay", "0s"));
        assertEquals(List.of("changed: the order the stores are asked in: local, staff"),
                lines(AuthChanges.of(two, Set.of(), swapped, Map.of())));
    }

    @Test
    void aStoresChangeSaysWhatChanged() {
        Map<String, String> now = new java.util.HashMap<>(OWN);
        now.put("auth.store.local.chap", "true");
        assertEquals(List.of("changed: identity store local: CHAP added"),
                lines(AuthChanges.of(OWN, Set.of(), form(now), Map.of())), "not \"its settings\"");
        now.put("auth.store.local.path", "/etc/radiusward/other");
        now.remove("auth.store.local.chap");
        assertEquals(List.of("changed: identity store local: path /etc/radiusward/users → /etc/radiusward/other"),
                lines(AuthChanges.of(OWN, Set.of(), form(now), Map.of())));
        Map<String, String> chap = new java.util.HashMap<>(OWN);
        chap.put("auth.store.local.chap", "true");
        assertEquals(List.of("changed: identity store local: CHAP removed"),
                lines(AuthChanges.of(chap, Set.of(), form(OWN), Map.of())), "its undo reads apart");
    }

    @Test
    void aPortTakenOutOfItsSettingsIsClosing() {
        VirtualServers.Port tcp = new VirtualServers.Port("auth", "tcp", 21936, "listening", 0, Double.NaN, "", 0,
                List.of());
        VirtualServers.Port udp = new VirtualServers.Port("auth", "udp", 21812, "listening", 0, Double.NaN, "", 0,
                List.of());
        VirtualServers.VirtualServer v = new VirtualServers.VirtualServer("rv", "database", "", List.of(tcp, udp), 0,
                List.of(), true, List.of(), "none", List.of(), 1, Map.of("auth.port", "21812"), null, null, List.of(), true,
                "", List.of(), 0, 0, null, List.of());
        assertTrue(v.closing(tcp), "TCP no longer in its settings: closing");
        assertTrue(!v.closing(udp), "UDP still there: listening");
        VirtualServers.VirtualServer file = new VirtualServers.VirtualServer("rv", "file", "", List.of(tcp), 0, List.of(),
                true, List.of(), "none", List.of(), 1, Map.of(), null, null, List.of(), true, "", List.of(), 0, 0, null,
                List.of());
        assertTrue(!file.closing(tcp), "a file's server: its settings not seen in full, never called closing");
    }
}
