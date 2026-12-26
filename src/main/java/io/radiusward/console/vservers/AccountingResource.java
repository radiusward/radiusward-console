/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Accounting (the mockups accounting.html, accounting-sessions.html, accounting-usage.html): the committed records,
 * the ended sessions and each user's usage, from the PostgreSQL sink, each exported as CSV. Its TACACS+ commands tab is
 * {@link AccountingTacacsResource}.
 */
@Path("/accounting")
@RolesAllowed(Roles.VIEWER)
public class AccountingResource {

    /** Rows of an export, at most. */
    static final int EXPORT_MAX = 10_000;

    @Inject
    AccountingRecords accountingRecords;

    @Inject
    EndedSessions endedSessions;

    @Inject
    UserUsage userUsage;

    @Inject
    NasNames names;

    @Inject
    SinkHealth sinkHealth;

    @Inject
    @Location("accounting-records")
    Template records;

    @Inject
    @Location("accounting-ended")
    Template ended;

    @Inject
    @Location("accounting-usage")
    Template usage;

    // ---- records ----

    @jakarta.ws.rs.core.Context
    jakarta.ws.rs.core.UriInfo uri;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Object records(@QueryParam("q") String q, @QueryParam("type") String type,
            @QueryParam("nas") String nas, @QueryParam("vs") String vs, @QueryParam("window") String window,
            @QueryParam("from") String from, @QueryParam("to") String to, @QueryParam("session") String session,
            @QueryParam("before") Long before, @QueryParam("selected") String selected,
            @QueryParam("from") String backTo, @QueryParam("part") String part) {
        if (uri.getRequestUri().getRawQuery() == null) { // Accounting from the menu: sessions first, raw records a tab
            return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create("/accounting/sessions")).build();
        }
        AccountingRecords.RecordFilter f = new AccountingRecords.RecordFilter(q, type, nas, vs, window, local(from),
                local(to), session, before, "true".equals(part));
        List<String> vss = names.virtualServers();
        EndedSessions.Ended theSession = session == null || session.isBlank() ? null
                : endedSessions.endedOne(session.trim(), names.of(vss));
        Map<Integer, String> nasNames = names.of(vss);
        AccountingRecords.Records r = accountingRecords.records(f, Times.zone(), nasNames,
                AccountingRecords.RECORDS_PAGE, f.session().isEmpty());
        // one session's records open on its newest: the Stop of an ended one, with its attributes
        String open = selected != null ? selected
                : !f.session().isEmpty() && !r.records().isEmpty() ? r.records().getFirst().id() : null;
        AccountingRecords.RecordDetail chosen = open == null ? null : accountingRecords.record(open, nasNames);
        Map<String, String> keep = recordQuery(f, from, to);
        Map<String, String> older = new LinkedHashMap<>(keep);
        if (!r.records().isEmpty()) {
            older.put("before", Long.toString(r.records().getLast().position()));
        }
        Map<String, String> withBefore = new LinkedHashMap<>(keep);
        if (f.before() != null) {
            withBefore.put("before", Long.toString(f.before()));
        }
        return records.data("r", r)
                .data("sinks", r.off() || !f.session().isEmpty() ? null : sinkHealth.read())
                .data("f", f)
                .data("chosen", chosen)
                .data("theSession", theSession)
                .data("startedText", r.records().stream().filter(x -> x.statusType() == AccountingRecords.START)
                        .map(x -> Times.clockOrDay(x.happenedAt())).findFirst()
                        .orElse(theSession == null ? "" : theSession.startedText()))
                // the last record's own time (newest first), as the timeline shows it; else the stored one
                .data("lastText", r.records().isEmpty() ? (theSession == null ? "" : theSession.stoppedText())
                        : Times.clockOrDay(r.records().getFirst().happenedAt()))
                .data("userOnline", theSession != null && !theSession.onlineNow()
                        && endedSessions.userOnline(theSession.user()))
                .data("timeline", f.session().isEmpty() ? null : timeline(r.records(), theSession))
                // one session opened: its own header; the Ended sessions tab when it has ended
                .data("tab", theSession != null && !theSession.onlineNow() ? "ended" : "records")
                // opened from Ended sessions: back to it as it was left, and nowhere else
                .data("back", backTo != null && backTo.matches("/accounting/sessions(\\?[A-Za-z0-9_.~%&=:+\\-]*)?")
                        ? backTo : null)
                .data("virtualServers", vss)
                .data("nasNames", new java.util.TreeSet<>(nasNames.values()))
                .data("query", query(keep))
                .data("here", query(withBefore))
                .data("olderQuery", r.records().isEmpty() ? "" : query(older))
                .data("fromText", from == null ? "" : from)
                .data("toText", to == null ? "" : to);
    }

    private static Map<String, String> recordQuery(AccountingRecords.RecordFilter f, String from, String to) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("q", f.q());
        m.put("type", f.type());
        m.put("nas", f.nas());
        m.put("vs", f.vs());
        m.put("window", f.window().equals("today") ? "" : f.window());
        if (f.window().equals("custom")) {
            m.put("from", from == null ? "" : from);
            m.put("to", to == null ? "" : to);
        }
        m.put("session", f.session());
        m.put("part", f.part() ? "true" : "");
        return m;
    }

    @GET
    @Path("export")
    @Produces("text/csv")
    public Response recordsExport(@QueryParam("q") String q, @QueryParam("type") String type,
            @QueryParam("nas") String nas, @QueryParam("vs") String vs, @QueryParam("window") String window,
            @QueryParam("from") String from, @QueryParam("to") String to, @QueryParam("session") String session,
            @QueryParam("part") String part) {
        AccountingRecords.RecordFilter f = new AccountingRecords.RecordFilter(q, type, nas, vs, window, local(from),
                local(to), session, null, "true".equals(part));
        AccountingRecords.Records r = accountingRecords.records(f, Times.zone(), names.of(names.virtualServers()),
                EXPORT_MAX, false);
        return r.off() || r.problem() != null ? unavailable(r.off(), r.problem())
                : csv(AccountingRecords.recordsCsv(r.records()), "accounting-records.csv");
    }

    /**
     * One session's records as a line, oldest first: its Start, how many Interims, its Stop and why, each as {@code
     * [what, when, tone]}; {@code null} without records.
     */
    static List<String[]> timeline(List<AccountingRecords.Record> newestFirst) {
        return timeline(newestFirst, null);
    }

    /**
     * As above; {@code session}, when known, ends a session closed without a Stop as the cluster closed it (Stop lost,
     * NAS restart, an operator) rather than as still open.
     */
    static List<String[]> timeline(List<AccountingRecords.Record> newestFirst, EndedSessions.Ended session) {
        if (newestFirst.isEmpty()) {
            return null;
        }
        List<AccountingRecords.Record> records = new java.util.ArrayList<>(newestFirst);
        java.util.Collections.reverse(records);
        List<String[]> out = new java.util.ArrayList<>();
        int interims = 0;
        for (AccountingRecords.Record x : records) {
            if (x.statusType() == AccountingRecords.INTERIM) {
                interims++;
                continue;
            }
            if (interims > 0) {
                out.add(new String[] {interims + (interims == 1 ? " interim update" : " interim updates"), "", ""});
                interims = 0;
            }
            if (x.statusType() == AccountingRecords.START) {
                out.add(new String[] {"Start", Times.clockOrDay(x.happenedAt()), ""});
            } else if (x.statusType() == AccountingRecords.STOP) {
                out.add(new String[] {"Stop", Times.clockOrDay(x.happenedAt())
                        + (x.causeText() == null ? "" : " · " + x.causeText()), x.causeTone()});
            }
        }
        if (interims > 0) {
            out.add(new String[] {interims + (interims == 1 ? " interim update" : " interim updates"),
                    "latest " + Times.clockOrDay(records.getLast().happenedAt()), ""});
        }
        if (records.stream().noneMatch(x -> x.statusType() == AccountingRecords.STOP)) {
            if (session != null && !session.onlineNow()) { // closed by the cluster: no Stop ever came
                out.add(new String[] {"closed", "by the cluster · " + session.howText(), session.tone()});
            } else {
                out.add(new String[] {"open", "no Stop yet", "warn"});
            }
        }
        return out;
    }

    /**
     * The quick filters of Ended sessions as {@code [label, on, query]}: one click turns one on or off, the other
     * filters kept. How it ended is one choice; Over 1 GB combines with it.
     */
    static List<String[]> chips(Map<String, String> keep) {
        List<String[]> out = new java.util.ArrayList<>();
        for (String[] c : new String[][] {{"badly", "Ended badly"}, {"lost-carrier", "Lost carrier"}, {"idle", "Stop lost"},
                {"admin", "By an admin"}, {"restart", "NAS restart"}, {"operator", "By an operator"}}) {
            boolean on = c[0].equals(keep.get("how"));
            Map<String, String> m = new LinkedHashMap<>(keep);
            m.put("how", on ? "" : c[0]);
            m.remove("page");
            out.add(new String[] {c[1], on ? "on" : "", query(m)});
        }
        boolean big = "true".equals(keep.get("big"));
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.put("big", big ? "" : "true");
        out.add(new String[] {"Over 1 GB", big ? "on" : "", query(m)});
        return out;
    }

    private static final java.time.format.DateTimeFormatter LOCAL =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    /**
     * The ended sessions' strip as {@code [x, normal y, normal height, bad y, bad height, label, query, mark]} in 30
     * units, each bar a link to its slice; a slice with any at least 4 units high; {@code mark}: an hour or a day.
     */
    static List<String[]> endedBars(List<EndedSessions.EndedBar> bars, Map<String, String> keep, String window) {
        List<String[]> out = new java.util.ArrayList<>();
        long max = bars.stream().mapToLong(EndedSessions.EndedBar::total).max().orElse(0);
        if (max == 0) {
            return out;
        }
        java.time.ZoneId z = Times.zone();
        java.time.LocalDate lastDay = null;
        int x = 0;
        for (EndedSessions.EndedBar b : bars) {
            long hb = b.bad() == 0 ? 0 : Math.max(4, Math.round(30.0 * b.bad() / max));
            long hn = b.normal() == 0 ? 0 : Math.max(b.bad() == 0 ? 4 : 1, Math.round(30.0 * b.total() / max) - hb);
            Map<String, String> m = new LinkedHashMap<>(keep);
            m.remove("page");
            m.put("window", "custom");
            m.put("from", b.from().atZone(z).format(LOCAL));
            m.put("to", b.to().atZone(z).plusMinutes(b.to().getEpochSecond() % 60 == 0 ? 0 : 1).format(LOCAL));
            if (!"custom".equals(window)) {
                m.put("was", window); // "← today" leads back out
            }
            java.time.ZonedDateTime at = b.from().atZone(z);
            String mark = "";
            if ("7d".equals(window)) {
                if (lastDay != null && !at.toLocalDate().equals(lastDay)) {
                    mark = at.toLocalDate().equals(java.time.LocalDate.now(z)) ? "today"
                            : at.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH));
                }
            } else if (at.getHour() % 6 == 0 && at.getMinute() == 0) {
                mark = at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
            }
            lastDay = at.toLocalDate();
            out.add(new String[] {Integer.toString(x), Long.toString(30 - hb - hn), Long.toString(hn),
                    Long.toString(30 - hb), Long.toString(hb), b.label(), query(m), mark});
            x += 10;
        }
        return out;
    }

    /** The label of the newest slice that has sessions, so the line under the strip never starts on an empty one. */
    static String lastWithSessions(List<String[]> bars) {
        for (int i = bars.size() - 1; i >= 0; i--) {
            if (!"0".equals(bars.get(i)[2]) || !"0".equals(bars.get(i)[4])) {
                return bars.get(i)[5];
            }
        }
        return "";
    }

    /** The filters with the window back to {@code was}, its custom from and to dropped. */
    static Map<String, String> backToWindow(Map<String, String> keep, String was) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.remove("from");
        m.remove("to");
        m.remove("page");
        m.put("window", was == null || "today".equals(was) ? "" : was);
        return m;
    }

    /** Each line of the ended summary with the link that lists its sessions, the page's other filters kept. */
    static List<List<String[]>> endedSummaryLinks(EndedSessions.EndedSummary s, Map<String, String> keep) {
        List<List<String[]>> out = new java.util.ArrayList<>();
        if (s == null) {
            return List.of(List.of(), List.of(), List.of());
        }
        for (int col = 0; col < 3; col++) {
            List<EndedSessions.EndedTop> tops = col == 0 ? s.how() : col == 1 ? s.where() : s.who();
            List<String[]> lines = new java.util.ArrayList<>();
            for (EndedSessions.EndedTop t : tops) {
                Map<String, String> m = new LinkedHashMap<>(keep);
                m.remove("page");
                if (col > 0) {
                    m.put("how", "badly"); // where and who of the bad endings: the same sessions listed
                }
                m.putAll(t.filter());
                lines.add(new String[] {t.label(), io.radiusward.console.Numbers.grouped(t.count()),
                        t.filter().isEmpty() ? "" : query(m)});
            }
            out.add(lines);
        }
        return out;
    }

    private static Map<String, String> without(Map<String, String> keep, String key) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.remove(key);
        return m;
    }

    /** A datetime-local field's value, in the viewer's zone; {@code null} when empty or not one. */
    static java.time.Instant local(String s) {
        try {
            return s == null || s.isBlank() ? null
                    : java.time.LocalDateTime.parse(s).atZone(Times.zone()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static java.time.LocalDate day(String s) {
        try {
            return s == null || s.isBlank() ? null : java.time.LocalDate.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- ended sessions ----

    @GET
    @Path("sessions")
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance ended(@QueryParam("q") String q, @QueryParam("how") String how,
            @QueryParam("nas") String nas, @QueryParam("vs") String vs, @QueryParam("window") String window,
            @QueryParam("from") String from, @QueryParam("to") String to, @QueryParam("page") Integer page,
            @QueryParam("big") String big, @QueryParam("ssid") String ssid, @QueryParam("sort") String sort,
            @QueryParam("user") String user, @QueryParam("was") String was) {
        EndedSessions.EndedFilter f = new EndedSessions.EndedFilter(q, how, nas, vs, window, local(from), local(to),
                page == null ? 0 : page, "true".equals(big) || "big".equals(how), ssid, sort, user);
        List<String> vss = names.virtualServers();
        Map<Integer, String> nasNames = names.of(vss);
        EndedSessions.EndedPage p = endedSessions.ended(f, Times.zone(), nasNames, EndedSessions.ENDED_PAGE);
        List<String[]> bars = new java.util.ArrayList<>();
        long idleChosen = "custom".equals(f.window()) ? endedSessions.idleCount(f, Times.zone(), nasNames) : -1;
        Map<String, String> keep = new LinkedHashMap<>(Map.of("q", f.q(), "how", f.how(), "nas", f.nas(), "vs", f.vs(),
                "window", f.window().equals("today") ? "" : f.window()));
        keep.put("big", f.big() ? "true" : "");
        keep.put("ssid", f.ssid());
        keep.put("user", f.user());
        bars.addAll(endedBars(endedSessions.endedStrip(f, Times.zone(), nasNames), keep, f.window()));
        keep.put("sort", f.sort());
        if (f.window().equals("custom")) {
            keep.put("from", from == null ? "" : from);
            keep.put("to", to == null ? "" : to);
        }
        Map<String, String> older = new LinkedHashMap<>(keep);
        older.put("page", Integer.toString(f.page() + 1));
        Map<String, String> newer = new LinkedHashMap<>(keep);
        newer.put("page", f.page() <= 1 ? "" : Integer.toString(f.page() - 1));
        return ended.data("p", p)
                .data("f", f)
                .data("virtualServers", vss)
                .data("nasNames", new java.util.TreeSet<>(nasNames.values()))
                .data("query", query(keep))
                .data("olderQuery", query(older))
                .data("newerQuery", f.page() == 0 ? null : query(newer))
                .data("cards", accountingRecords.cards(f.vs(), Times.zone(), nasNames))
                .data("sinks", sinkHealth.read())
                .data("chips", chips(keep))
                .data("summaryLinks", endedSummaryLinks(p.summary(), keep))
                .data("bars", bars)
                .data("barsWidth", bars.size() * 10)
                .data("barsLastLabel", lastWithSessions(bars))
                // a chosen time: its own Stop lost count, not the whole day's
                .data("idleChosen", idleChosen)
                .data("idleChosenPercent", p.total() == 0 ? 0 : Math.round(100.0 * idleChosen / p.total()))
                .data("idleChosenHigh", p.total() > 0 && idleChosen * 10 >= p.total()) // 10 % or more, as the day's
                .data("chosenQuery", query(without(without(keep, "how"), "page")))
                // after a bar was clicked: the chosen time counted above, and the way back to the whole window
                .data("wasText", "custom".equals(f.window()) && was != null && List.of("today", "7d").contains(was)
                        ? (was.equals("today") ? "today" : "7 days") : null)
                .data("wasQuery", query(backToWindow(keep, was)))
                .data("ssidOff", query(without(keep, "ssid")))
                .data("userOff", query(without(keep, "user")))
                .data("unsorted", query(without(without(keep, "sort"), "page")))
                .data("filtered", !(f.q() + f.how() + f.nas() + f.vs() + f.ssid() + f.user()).isEmpty() || f.big())
                .data("backHere", URLEncoder.encode("/accounting/sessions" + (query(keep).isEmpty() ? "" : "?" + query(keep)),
                        StandardCharsets.UTF_8))
                .data("kept", sinkHealth.retention())
                .data("fromText", from == null ? "" : from)
                .data("toText", to == null ? "" : to);
    }

    @GET
    @Path("sessions/export")
    @Produces("text/csv")
    public Response endedExport(@QueryParam("q") String q, @QueryParam("how") String how, @QueryParam("nas") String nas,
            @QueryParam("vs") String vs, @QueryParam("window") String window, @QueryParam("from") String from,
            @QueryParam("to") String to, @QueryParam("big") String big) {
        EndedSessions.EndedPage p = endedSessions.ended(new EndedSessions.EndedFilter(q, how, nas, vs, window, local(from),
                local(to), 0, "true".equals(big) || "big".equals(how)), Times.zone(),
                names.of(names.virtualServers()), EXPORT_MAX);
        return p.off() || p.problem() != null ? unavailable(p.off(), p.problem())
                : csv(EndedSessions.endedCsv(p.sessions()), "ended-sessions.csv");
    }

    // ---- usage ----

    @GET
    @Path("usage")
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance usage(@QueryParam("month") String month, @QueryParam("vs") String vs,
            @QueryParam("q") String q, @QueryParam("group") String group, @QueryParam("from") String from,
            @QueryParam("to") String to, @QueryParam("sort") String sort, @QueryParam("page") Integer page) {
        UserUsage.UsageFilter f = new UserUsage.UsageFilter(month, vs, q, group, day(from), day(to), sort,
                page == null ? 0 : page);
        java.time.YearMonth shown = f.yearMonth(Times.zone());
        UserUsage.UsagePage p = userUsage.usage(f, Times.zone(), UserUsage.PAGE);
        java.time.YearMonth now = java.time.YearMonth.now(Times.zone());
        return usage.data("p", p)
                .data("f", f)
                .data("shown", f.custom() ? "custom" : shown.toString())
                .data("shownText", f.custom() ? periodText(f) : monthText(shown))
                .data("fromText", f.fromDay() == null ? "" : f.fromDay().toString())
                .data("toText", f.toDay() == null ? "" : f.toDay().toString())
                .data("months", List.of(now, now.minusMonths(1), now.minusMonths(2)).stream()
                        .map(m -> new String[] {m.toString(), monthText(m)})
                        .toList())
                .data("virtualServers", names.virtualServers())
                .data("query", query(usageQuery(f)))
                .data("first", (long) f.page() * UserUsage.PAGE + 1)
                .data("last", (long) f.page() * UserUsage.PAGE + p.users().size())
                .data("sortQuery", query(without(usageQuery(f), "sort")))
                .data("newerQuery", f.page() == 0 ? null : query(paged(usageQuery(f), f.sort(), f.page() - 1)))
                .data("lastPageQuery", p.total() == null || p.total().users() == 0 ? null
                        : query(paged(usageQuery(f), f.sort(), (int) ((p.total().users() - 1) / UserUsage.PAGE))))
                .data("olderQuery", query(paged(usageQuery(f), f.sort(), f.page() + 1)));
    }

    private static Map<String, String> paged(Map<String, String> m, String sort, int page) {
        Map<String, String> out = new LinkedHashMap<>(m);
        out.put("sort", "data".equals(sort) ? "" : sort);
        out.put("page", page == 0 ? "" : String.valueOf(page));
        return out;
    }

    private static Map<String, String> usageQuery(UserUsage.UsageFilter f) {
        Map<String, String> m = new LinkedHashMap<>(Map.of("month", f.month(), "vs", f.vs(), "q", f.q(),
                "group", f.group()));
        if (f.custom()) {
            m.put("from", f.fromDay() == null ? "" : f.fromDay().toString());
            m.put("to", f.toDay() == null ? "" : f.toDay().toString());
        }
        return m;
    }

    static String periodText(UserUsage.UsageFilter f) {
        java.time.LocalDate from = f.fromDay() != null ? f.fromDay()
                : java.time.YearMonth.now(Times.zone()).atDay(1);
        java.time.LocalDate to = f.toDay() != null ? f.toDay() : java.time.LocalDate.now(Times.zone());
        java.time.format.DateTimeFormatter d = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy",
                java.util.Locale.ENGLISH);
        return from.format(d) + " – " + to.format(d);
    }

    @GET
    @Path("usage/export")
    @Produces("text/csv")
    public Response usageExport(@QueryParam("month") String month, @QueryParam("vs") String vs,
            @QueryParam("q") String q, @QueryParam("group") String group, @QueryParam("from") String from,
            @QueryParam("to") String to, @QueryParam("anonymise") boolean anonymise) {
        UserUsage.UsageFilter f = new UserUsage.UsageFilter(month, vs, q, group, day(from), day(to));
        UserUsage.UsagePage p = userUsage.usage(f, Times.zone(), EXPORT_MAX);
        return p.off() || p.problem() != null ? unavailable(p.off(), p.problem())
                : csv(UserUsage.usageCsv(p.users(), anonymise),
                        "usage-" + (f.custom() ? (f.fromDay() + "-to-" + f.toDay()).replace("null", "")
                                : f.yearMonth(Times.zone()).toString()) + (anonymise ? "-anonymised" : "") + ".csv");
    }

    static String monthText(java.time.YearMonth m) {
        return m.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " "
                + m.getYear();
    }

    private static Response unavailable(boolean off, String problem) {
        return Response.status(503).type(MediaType.TEXT_PLAIN)
                .entity(off ? "no accounting database configured" : problem).build();
    }

    private static Response csv(String body, String file) {
        return Response.ok(body)
                .type("text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"" + file + "\"")
                .header("Cache-Control", "no-store")
                .build();
    }

    /** The non-empty values as a query string, in a fixed order. */
    static String query(Map<String, String> values) {
        StringBuilder b = new StringBuilder();
        new java.util.TreeMap<>(values).forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        });
        return b.toString();
    }
}
