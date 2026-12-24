/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * What saving "Who may log in" changes, in words, before it is saved: what is removed, what is added, what changes. The
 * Delete page lists what goes the same way. Compared with the settings the virtual server has now.
 */
public final class AuthChanges {

    /** One line: {@code removed}, {@code added} or {@code changed}, and what. */
    public record Change(String kind, String text) {}

    private AuthChanges() {}

    /**
     * From {@code before} (its settings now) to {@code now} (the form); {@code poolUse} each pool's use in words, by its
     * name ({@code 0 of 11 in use}), where known.
     */
    static List<Change> of(Map<String, String> before, Set<String> secrets, AuthForm now, Map<String, String> poolUse) {
        AuthForm was = AuthForm.of(before, secrets);
        List<Change> out = new ArrayList<>();
        if (was.own() && !now.own()) { // back to default's: everything of its own goes
            for (AuthForm.Store s : was.filled()) {
                out.add(new Change("removed", "its own identity store " + s.name()));
            }
            for (String p : LimitsForm.names(before.get("auth.pools"))) {
                String use = poolUse.get(p);
                out.add(new Change("removed", "its IP pool " + p + (use == null ? "" : ", " + use)));
            }
            for (String c : LimitsForm.names(before.get("auth.counters"))) {
                out.add(new Change("removed", "its usage counter " + c));
            }
            if (before.containsKey("auth.rules")) {
                out.add(new Change("removed", "its rules file " + before.get("auth.rules")));
            }
            if (before.containsKey("auth.eap.methods")) { // only an EAP it was given, not the form's default
                out.add(new Change("removed", "its own EAP (" + eap(was.eapMethods()) + ")"));
            }
            out.add(new Change("added", "default's users can log in here, with default's identity stores and EAP"));
            out.add(new Change("changed", "a change to default's settings changes it too"));
            return out;
        }
        if (!was.own() && now.own()) { // settings of its own: default's users no longer log in here
            for (AuthForm.Store s : now.filled()) {
                out.add(new Change("added", "its own identity store " + s.name()));
            }
            if (!now.eapMethods().isEmpty()) {
                out.add(new Change("added", "its own EAP (" + eap(now.eapMethods()) + ")"));
            }
            out.add(new Change("removed", "default's users can no longer log in here: only its own stores' users"));
            return out;
        }
        if (!now.own()) {
            return out; // default's, as before: nothing changes
        }
        Map<String, AuthForm.Store> old = new java.util.LinkedHashMap<>();
        was.filled().forEach(s -> old.put(s.name(), s));
        Set<String> kept = new LinkedHashSet<>();
        for (AuthForm.Store s : now.filled()) {
            AuthForm.Store o = old.get(s.name());
            if (o == null) {
                out.add(new Change("added", "identity store " + s.name()));
            } else {
                kept.add(s.name());
                for (String d : differences(o, s)) {
                    out.add(new Change("changed", "identity store " + s.name() + ": " + d));
                }
                if (!s.password().isEmpty()) {
                    out.add(new Change("changed", "identity store " + s.name() + ": a new password"));
                }
            }
        }
        for (String n : old.keySet()) {
            if (!kept.contains(n) && now.filled().stream().noneMatch(s -> s.name().equals(n))) {
                out.add(new Change("removed", "identity store " + n));
            }
        }
        List<String> oldOrder = old.keySet().stream().filter(kept::contains).toList();
        List<String> newOrder = now.filled().stream().map(AuthForm.Store::name).filter(kept::contains).toList();
        if (!oldOrder.equals(newOrder)) {
            out.add(new Change("changed", "the order the stores are asked in: " + String.join(", ", newOrder)));
        }
        if (!was.eapMethods().equals(now.eapMethods())) {
            out.add(new Change("changed", "EAP: " + words(was.eapMethods()) + " → " + words(now.eapMethods())));
        }
        if (!Objects.equals(blankless(was.eapCertificate()), blankless(now.eapCertificate()))) {
            out.add(new Change("changed", "the EAP certificate: " + or(was.eapCertificate()) + " → "
                    + or(now.eapCertificate())));
        }
        if (!Objects.equals(was.totpMode(), now.totpMode()) || !Objects.equals(was.totpDigits(), now.totpDigits())) {
            out.add(new Change("changed", "one-time codes"));
        }
        if (!Objects.equals(blankless(was.rejectDelay()), blankless(now.rejectDelay()))) {
            out.add(new Change("changed", "the reject delay: " + or(was.rejectDelay()) + " → " + or(now.rejectDelay())));
        }
        return out;
    }

    /** What differs between a store as it is and as the form has it: {@code CHAP added}, {@code path a → b}. */
    static List<String> differences(AuthForm.Store a, AuthForm.Store b) {
        List<String> out = new ArrayList<>();
        if (a.chap() != b.chap()) {
            out.add(b.chap() ? "CHAP added" : "CHAP removed");
        }
        if (a.mschap() != b.mschap()) {
            out.add(b.mschap() ? "MS-CHAP added" : "MS-CHAP removed");
        }
        String[][] fields = {
            {"type", a.type(), b.type()}, {"path", a.path(), b.path()}, {"URL", a.url(), b.url()},
            {"user", a.user(), b.user()}, {"bind DN", a.bindDn(), b.bindDn()}, {"base DN", a.baseDn(), b.baseDn()},
            {"user filter", a.userFilter(), b.userFilter()}};
        for (String[] f : fields) {
            if (!Objects.equals(blankless(f[1]), blankless(f[2]))) {
                out.add(f[0] + " " + or(f[1]) + " → " + or(f[2]));
            }
        }
        return out;
    }

    private static String words(List<String> methods) {
        return methods.isEmpty() ? "off" : eap(methods);
    }

    /** EAP methods as the console writes them everywhere: {@code TLS, PEAP, TTLS}. */
    private static String eap(List<String> methods) {
        return String.join(", ", methods.stream().map(m -> m.toUpperCase(java.util.Locale.ROOT)).toList());
    }

    private static String blankless(String s) {
        return s == null || s.isBlank() ? "" : s.strip();
    }

    private static String or(String s) {
        return blankless(s).isEmpty() ? "none" : blankless(s).replaceFirst("^db:", "");
    }
}
