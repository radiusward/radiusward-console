/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * What the Overview shows, gathered from the pages that know it. Every open Overview asks every ten seconds, so a
 * reading is kept a few seconds for all of them, and the wide windows a minute.
 */
@ApplicationScoped
public class Overview {

    static final Duration FRESH = Duration.ofSeconds(8);
    static final Duration WIDE = Duration.ofMinutes(1);

    /** The virtual servers listed; the rest are on their own page. */
    static final int SHOWN = 8;

    @Inject
    VirtualServers servers;

    @Inject
    NasClients nasClients;

    @Inject
    Certificates certificates;

    @Inject
    Realms realms;

    @Inject
    SinkHealth sinkHealth;

    @Inject
    Tacacs tacacs;

    @Inject
    VirtualServerAccounting accounting;

    @Inject
    AccountingDatabase db;

    /** One part of the health line: its name, how it fares in a word or two, and the page that shows more. */
    public record Part(String name, String href, String tone, String text) {}

    /** A virtual server now: its open sessions, and its requests a second ("—" before a second reading). */
    public record Now(String name, String rate, boolean asked, long sessions) {}

    /** A virtual server on the page: now, and its logins of the chosen time. */
    public record Row(Now now, LoginBreakdown.OfServer logins) {

        boolean busy() {
            return logins.logins() > 0 || now.sessions() > 0 || now.asked();
        }
    }

    /** The busy virtual servers, the busiest first; {@code withLogins} and {@code quiet} count all there are. */
    public record Servers(List<Row> rows, long busy, long withLogins, long quiet, int all) {}

    /**
     * One reading: the problems, the worst first; how each part fares; the sessions open now, negative when not known;
     * the requests a second, "—" before a second reading; the virtual servers; what was not looked at.
     */
    public record Reading(Instant at, List<Attention> attention, List<Part> parts, long sessions, String rate,
            List<Now> servers, boolean several, List<Unread> unread) {

        public String atText() {
            return Times.clock(at);
        }

        public long count(String tone) {
            return attention.stream().filter(a -> a.severity().tone().equals(tone)).count();
        }

        public long bad() {
            return count("bad");
        }

        public long warnings() {
            return count("warn");
        }

        public long notes() {
            return count("info");
        }

        private long partsOf(String tone) {
            return parts.stream().filter(p -> p.tone().equals(tone)).count();
        }

        /** Shown at once: every critical one, and as many more as make six. */
        public List<Attention> first() {
            return attention.subList(0, firstCount());
        }

        /** Folded away below them. */
        public List<Attention> more() {
            return attention.subList(firstCount(), attention.size());
        }

        private int firstCount() {
            int n = (int) Math.max(bad(), 6);
            return attention.size() <= n + 1 ? attention.size() : n; // never folds a single one
        }
    }

    /** What could not be looked at, and why: silence about it would read as "fine". */
    public record Unread(String what, String why) {}

    /** The login tables of a window; {@code off} without a database, {@code problem} why it could not be read. */
    public record Logins(LoginBreakdown shown, boolean off, String problem) {}

    private record Kept<T>(T value, Instant until) {}

    private final Map<String, Kept<?>> kept = new ConcurrentHashMap<>();

    /** The lost Stops of a day's sessions: a heavier query, read within a reading, so kept apart from {@link #kept}. */
    private volatile Kept<List<long[]>> stops;

    /** {@code key}'s value, read again once it is older than {@code age}; one reader at a time, the others wait. */
    @SuppressWarnings("unchecked") // a key always keeps the same type
    private <T> T keep(String key, Duration age, Supplier<T> read) {
        return (T) kept.compute(key, (k, was) -> was != null && was.until().isAfter(Instant.now()) ? was
                : new Kept<>(read.get(), Instant.now().plus(age))).value();
    }

    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);

    /** {@code 28 Dec 10:00} for the viewer. */
    public static String when(Instant at) {
        return at.atZone(Times.zone()).format(WHEN);
    }

    /** Forgets what was read: for tests that change the servers in between. */
    void forget() {
        kept.clear();
        stops = null;
    }

    public Reading read() {
        return keep("reading", FRESH, () -> gather(Instant.now()));
    }

    /** The login tables of {@code window} ({@code hour}, {@code today}, {@code 7d}), today where the viewer is. */
    public Logins logins(String window, ZoneId zone) {
        LoginFilter f = new LoginFilter("", "", "", "", "", "", window, null, null, null);
        boolean hour = f.window().equals("hour");
        String key = "logins " + f.window() + (hour ? "" : " " + zone);
        return keep(key, hour ? FRESH : WIDE, () -> logins(f, zone));
    }

    private Logins logins(LoginFilter f, ZoneId zone) {
        if (!db.available()) {
            return new Logins(LoginBreakdown.NONE, true, null);
        }
        Instant now = Instant.now();
        try (Connection c = db.connection()) {
            return new Logins(!TacacsLog.exists(c, "auth_log") ? LoginBreakdown.NONE
                    : LoginBreakdown.read(c, f, f.since(now, zone), now), false, null);
        } catch (SQLException e) {
            db.failed("Overview.logins", e);
            return new Logins(LoginBreakdown.NONE, false, TacacsLog.problem(e));
        }
    }

    private Reading gather(Instant at) {
        List<Attention> found = new ArrayList<>();
        List<Part> parts = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        Map<Integer, String> nasNames = new HashMap<>();
        List<Unread> unread = new ArrayList<>();
        int reporting = 0;
        if (!all.ok()) { // one line for all: asking on would only wait for each
            found.add(new Attention(Attention.Severity.BAD, "The RADIUS servers do not answer the console", all.problem(),
                    "/settings#connections", "See connections", null, null));
            parts.add(new Part("RADIUS servers", "/vservers", "bad", "no answer"));
        } else {
            reporting = askServers(all, at, found, parts, nasNames, unread);
        }
        Map<String, VirtualServerAccounting.Health> health = accounting.health();
        long sessions = askDatabase(found, parts, nasNames, at)
                ? health.values().stream().mapToLong(VirtualServerAccounting.Health::online).sum() : -1;
        found.sort(Comparator.comparing(Attention::severity)); // stable: a rule's own order stays
        List<Now> now = all.servers().stream().map(v -> new Now(v.name(), v.rate(),
                v.ports().stream().anyMatch(p -> p.perSecond() > 0),
                health.containsKey(v.name()) ? health.get(v.name()).online() : 0)).toList();
        double rate = all.servers().stream().flatMap(v -> v.ports().stream())
                .mapToDouble(VirtualServers.Port::perSecond).sum();
        return new Reading(at, List.copyOf(found), List.copyOf(parts), sessions,
                !all.ok() || Double.isNaN(rate) ? "—" : VirtualServers.format(rate), now, reporting > 1,
                List.copyOf(unread));
    }

    /** The virtual servers of {@code reading} with their logins of a window. */
    public static Servers servers(Reading reading, LoginBreakdown logins) {
        List<Row> busy = reading.servers().stream()
                .map(n -> new Row(n, logins.servers().getOrDefault(n.name(), LoginBreakdown.OfServer.NONE)))
                .filter(Row::busy)
                .sorted(Comparator.comparing((Row r) -> r.logins().logins()).reversed()
                        .thenComparing(Comparator.comparing((Row r) -> r.now().sessions()).reversed())
                        .thenComparing(r -> r.now().name()))
                .toList();
        return new Servers(busy.stream().limit(SHOWN).toList(), busy.size(),
                busy.stream().filter(r -> r.logins().logins() > 0).count(), reading.servers().size() - busy.size(),
                reading.servers().size());
    }

    /** The logins over the window, as the Login log draws them; the days by their short names: the chart is narrow. */
    public static List<String[]> bars(Logins logins, String window) {
        LoginStatistics.Strip strip = logins.shown().strip();
        List<String[]> bars = LoginsResource.bars(strip, Map.of(), window);
        if (window.equals("7d")) {
            for (int i = 0; i < bars.size(); i++) {
                String[] bar = bars.get(i);
                if (!bar[7].isEmpty()) { // today too: its first bars are at the edge, where the word is cut off
                    bar[7] = strip.bars().get(i).from().atZone(Times.zone()).format(WEEKDAY);
                }
            }
        }
        return bars;
    }

    /** What the window is compared with, in words. */
    public static String before(String window) {
        return switch (window) {
            case "7d" -> "the 7 days before";
            case "today" -> "by this time yesterday";
            default -> "the hour before";
        };
    }

    /** What the RADIUS servers know: how many of them report. */
    private int askServers(VirtualServers.Reading all, Instant now, List<Attention> found, List<Part> parts,
            Map<Integer, String> nasNames, List<Unread> unread) {
        CertificatePage certs = certificates.page(all.servers());
        found.addAll(AttentionRules.certificates(certs, now));
        note(unread, "certificates", certs.problem());
        List<String> up = certs.servers().stream().filter(s -> !s.stale()).map(LoadedServer::name).toList();
        List<String> stale = certs.servers().stream().filter(LoadedServer::stale).map(LoadedServer::name).toList();
        int known = up.size() + stale.size();
        parts.add(new Part("RADIUS servers", "/vservers", stale.isEmpty() ? "ok" : "bad",
                known == 0 ? "answer" : up.size() + " of " + known));

        SinkHealth.Health sinks = sinkHealth.read();
        found.addAll(AttentionRules.sinks(sinks));
        note(unread, "sinks", sinks.clusterSilent() ? null : sinks.problem());
        if (sinks.clusterSilent()) {
            parts.add(new Part("Cluster", "/accounting", "bad", "no answer"));
        } else if (sinks.problem() == null) {
            parts.add(new Part("Cluster", "/accounting", "ok", "answers"));
        }
        for (SinkHealth.Sink s : sinks.sinks()) {
            Attention.Severity bad = AttentionRules.sinkSeverity(s);
            parts.add(new Part("Export to " + s.name(), "/accounting", bad == null ? "ok" : bad.tone(),
                    bad != null ? s.stateText() : s.caughtUp() ? "up to date" : s.behind() + " to go"));
        }

        found.addAll(AttentionRules.virtualServers(all.servers()));
        Realms.Page proxy = realms.page();
        found.addAll(AttentionRules.homeServers(proxy));
        note(unread, "home servers", proxy.problem());
        if (!proxy.homes().isEmpty()) {
            parts.add(homeServers(proxy.homes()));
        }
        NasClients.Listing nas = nasClients.of(null);
        nas.entries().forEach(e -> nasNames.put(NasNames.id(e.name(), e.settings().get("id")), e.name()));
        note(unread, "NAS clients", nas.problem());
        NasClients.Unknowns unknown = nasClients.unknown();
        note(unread, "unknown addresses", unknown.problem());
        found.addAll(AttentionRules.nasClients(nas.entries(), unknown.senders(), now));
        Tacacs.Page rules = tacacs.page();
        note(unread, "whether the servers run the same", rules.problem());
        found.addAll(AttentionRules.tacacs(rules));
        return up.size() + stale.size();
    }

    private static void note(List<Unread> unread, String what, String problem) {
        if (problem != null) {
            unread.add(new Unread(what, problem));
        }
    }

    static Part homeServers(List<Realms.HomeRow> homes) {
        List<Realms.HomeRow> used = homes.stream().filter(h -> !h.drained()).toList();
        long silent = used.stream().filter(h -> h.byServer().stream().anyMatch(x -> !x.alive())).count();
        boolean slow = used.stream().anyMatch(h -> h.state().tone().equals("warn"));
        long drained = homes.size() - used.size();
        return new Part("Home servers", "/realms", silent > 0 ? "bad" : slow || drained > 0 ? "warn" : "ok",
                (used.size() - silent) + " of " + homes.size() + (slow ? ", slow" : "")
                        + (drained > 0 ? ", " + drained + " drained" : ""));
    }

    /** What the accounting database knows; whether it answered with its sessions. */
    private boolean askDatabase(List<Attention> found, List<Part> parts, Map<Integer, String> nasNames, Instant now) {
        if (!db.available()) {
            return false;
        }
        String name = "Accounting database";
        try (Connection c = db.connection()) {
            boolean sessions = TacacsLog.exists(c, "accounting_session");
            if (sessions) {
                Kept<List<long[]>> last = stops;
                if (last == null || last.until().isBefore(now)) {
                    last = new Kept<>(lostStops(c, now), now.plus(WIDE));
                    stops = last;
                }
                found.addAll(AttentionRules.lostStops(last.value().stream().map(s -> new AttentionRules.LostStops(
                        nasNames.get((int) s[0]), s[1], s[2])).toList()));
            }
            parts.add(new Part(name, "/accounting", "ok", "answers"));
            return sessions;
        } catch (SQLException e) {
            db.failed("Overview.database", e);
            found.add(new Attention(Attention.Severity.BAD, "The accounting database does not answer",
                    "no sessions, logins or records can be shown: " + TacacsLog.problem(e), "/settings#connections",
                    "See connections", null, null));
            parts.add(new Part(name, "/accounting", "bad", "no answer"));
            return false;
        }
    }

    private List<long[]> lostStops(Connection c, Instant now) {
        try {
            return LoginBreakdown.lostStops(c, now.minus(Duration.ofDays(1)));
        } catch (SQLException e) {
            db.failed("Overview.lostStops", e);
            return List.of();
        }
    }
}
