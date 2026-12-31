/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One traced login as a page explains it: how far it got, a line for each step in the order the server took them, and
 * its rounds with those that only waited for the device folded together. The words stay the server's own.
 */
public record TraceView(List<Line> path, List<Round> rounds, String why, String stopped) {

    /**
     * Where a login can stop, by how the server's reason begins: it keeps every reason under the stage {@code decision},
     * so the step it belongs to is told by its words. Read alike by Java and PostgreSQL ({@code ~}), which filters the
     * list by them; a reason none of them knows is shown with the decision itself.
     */
    enum Stop {
        STORE("store", "^(user not in any store|identity stores? unavailable|SIM subscriber|no usable SIM|SIM keys)"),
        PASSWORD("password", "^(wrong password|no password|wrong TOTP|TOTP|no TOTP|CHAP|no NT|no credential|no cleartext|the verifier)"),
        TLS("tls", "^(TLS |EAP abandoned in the TLS|(no )?client certificate|server certificate"
                + "|identity is not a name of the client certificate)"),
        EAP("eap", "^EAP"),
        CHECK("check", "^(outside Login-Time|Login-Time|expired|Expire-After|a check item|Auth-Type|usage |Simultaneous-Use"
                + "|first login|rejected by a rule|credentials or method)"),
        POOL("pool", "^(IP pool|no such pool)"),
        RULE("rule", "^(rule|denied by|service )");

        final String stage;
        final String regex;
        private final Pattern pattern;

        Stop(String stage, String regex) {
            this.stage = stage;
            this.regex = regex;
            this.pattern = Pattern.compile(regex);
        }

        /** The step {@code why} belongs to; {@code null} when its words do not say. */
        static Stop of(String why) {
            for (Stop s : values()) {
                if (why != null && s.pattern.matcher(why).find()) {
                    return s;
                }
            }
            return null;
        }

        static Stop byStage(String stage) {
            for (Stop s : values()) {
                if (s.stage.equals(stage)) {
                    return s;
                }
            }
            return null;
        }
    }

    /** One step of the way: {@code ok}, {@code bad} (it stopped here) or {@code off} (not decided yet). */
    public record Line(String state, String stageText, String text) {

        public String mark() {
            return state.equals("ok") ? "✓" : state.equals("bad") ? "✕" : "–";
        }
    }

    /** One round, or several in a row that only waited for the device; {@code open}: the one that decided. */
    public record Round(int from, int to, String title, boolean bad, boolean open, long micros, List<Traces.Step> steps) {

        public String label() {
            return from == to ? "Round " + from : "Rounds " + from + "–" + to;
        }

        public String tookText() {
            return Traces.took(micros);
        }
    }

    /** What the servers say at every round of a login that goes on. */
    private static final Pattern WAITING = Pattern.compile("^EAP round \\d+ of ");

    /** Why a login was not accepted, from its last round: the first reason given; {@code null} for one accepted. */
    static String why(Traces.Kept last) {
        if (last.accepted() || "Access-Challenge".equals(last.decision())) {
            return null;
        }
        for (Traces.Step s : last.steps()) {
            if (s.stage().equals("decision")) {
                return s.text();
            }
        }
        for (Traces.Step s : last.steps().reversed()) {
            if (s.text().startsWith("EAP abandoned") || s.text().equals("credentials or method rejected")
                    || s.text().equals("no answer")) {
                return s.text();
            }
        }
        return null;
    }

    /** The login of {@code rounds}, its rounds in order (one for a login without EAP). */
    static TraceView of(List<Traces.Kept> rounds) {
        Traces.Kept last = rounds.getLast();
        String why = why(last);
        Stop stop = Stop.of(why);
        return new TraceView(path(rounds, why, stop), fold(rounds), why, stop == null ? null
                : new Traces.Step(stop.stage, "").stageText());
    }

    private static List<Line> path(List<Traces.Kept> rounds, String why, Stop stop) {
        Traces.Kept last = rounds.getLast();
        Map<String, Set<String>> said = new LinkedHashMap<>(); // the stages in the order the server came to them
        for (Traces.Kept k : rounds) {
            for (Traces.Step s : k.steps()) {
                boolean itself = s.text().equals(why) || s.stage().equals("decision") || s.stage().equals("request")
                        || s.stage().equals("reply") || s.text().equals("no answer") || WAITING.matcher(s.text()).find();
                if (!itself) {
                    said.computeIfAbsent(s.stage(), x -> new LinkedHashSet<>()).add(s.text());
                }
            }
        }
        List<Line> out = new ArrayList<>();
        out.add(new Line("ok", "Request", "from " + last.nas()
                + (last.station() == null || last.station().isEmpty() ? "" : ", device " + last.station())));
        said.forEach((stage, texts) -> {
            if (stop == null || !stop.stage.equals(stage)) {
                out.add(new Line("ok", new Traces.Step(stage, "").stageText(), String.join("; ", texts)));
            }
        });
        if (stop != null) {
            out.add(new Line("bad", new Traces.Step(stop.stage, "").stageText(),
                    why + (rounds.size() > 1 ? " (round " + last.round() + ")" : "")));
        }
        if ("Access-Challenge".equals(last.decision())) {
            out.add(new Line("off", "Decision", "none yet: the server waits for the device's next answer"));
        } else {
            out.add(new Line(last.accepted() ? "ok" : "bad", "Decision",
                    last.decision() + (stop == null && why != null ? ": " + why : "")));
        }
        return List.copyOf(out);
    }

    private static List<Round> fold(List<Traces.Kept> rounds) {
        List<Round> out = new ArrayList<>();
        for (Traces.Kept k : rounds) {
            String title = title(k);
            boolean last = k == rounds.getLast();
            Round before = out.isEmpty() ? null : out.getLast();
            if (title == null && !last && before != null && before.title() == null) {
                List<Traces.Step> steps = new ArrayList<>(before.steps());
                steps.addAll(k.steps());
                out.set(out.size() - 1, new Round(before.from(), k.round(), null, false, false,
                        before.micros() + k.micros(), List.copyOf(steps)));
            } else {
                out.add(new Round(k.round(), k.round(), title, last && k.rejected(), last, k.micros(), k.steps()));
            }
        }
        return List.copyOf(out);
    }

    /** What happened in a round; {@code null} when it only passed the method on and waited for the device. */
    private static String title(Traces.Kept k) {
        String why = why(k);
        if (why != null) {
            return why;
        }
        List<String> said = k.steps().stream()
                .filter(s -> Set.of("eap", "tls", "tunnel").contains(s.stage()) && !WAITING.matcher(s.text()).find())
                .map(Traces.Step::text).distinct().toList();
        return said.isEmpty() ? null : String.join("; ", said);
    }
}
