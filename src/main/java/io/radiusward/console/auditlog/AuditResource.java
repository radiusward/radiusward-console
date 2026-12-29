/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.MacText;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.ConsoleUsers;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The audit log for admins: filters, paging by entry id (stable while new entries arrive), one entry's panel with its
 * details and links, and the export of what the filters match (itself an audit entry; at most 10,000 rows).
 */
@Path("/audit")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class AuditResource {

    @Inject
    io.radiusward.console.settings.Settings settings;

    static final int PAGE = 50;
    static final int EXPORT_MAX = 10_000;
    /** The list counts matches up to here and shows "10,000+" beyond. */
    static final long COUNT_CAP = 10_000;
    static final DateTimeFormatter ROW_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    static final DateTimeFormatter ROW_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH);
    static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss xxx", Locale.ENGLISH);
    /** CSV times are UTC (2026-12-14T09:46:12Z): files go into other tools and are compared with other logs. */
    static final DateTimeFormatter CSV_TIME = DateTimeFormatter.ISO_INSTANT;

    /** The kind tabs: their parameter, label and the kinds they show. */
    record Tab(String key, String label, Set<AuditEntry.Kind> kinds) {}

    static final List<Tab> TABS = List.of(
            new Tab("", "All", Set.of()),
            new Tab("changes", "Changes", Set.of(AuditEntry.Kind.CHANGE)),
            new Tab("actions", "Actions", Set.of(AuditEntry.Kind.ACTION)),
            new Tab("security", "Security", Set.of(AuditEntry.Kind.SECURITY)),
            new Tab("sign-ins", "Sign-ins", Set.of(AuditEntry.Kind.SIGN_IN)),
            new Tab("deletes", "Deletes", Set.of(AuditEntry.Kind.DELETE)));

    /** The filters, from the address (the export form sends the same fields).*/
    public static class Filters {
        @QueryParam("q") public String q;
        @QueryParam("who") public String who;
        @QueryParam("area") public String area;
        @QueryParam("kind") public String kind;
        @QueryParam("period") public String period;
        @QueryParam("from") public String from;
        @QueryParam("to") public String to;
        @QueryParam("object") public String object;
        @QueryParam("address") public String address;
        /** A virtual server and everything of it (its NAS clients): its History. */
        @QueryParam("vs") public String vs;
        /** {@code true}: sign-ins left out, so the changes between them read together. */
        @QueryParam("quiet") public String quiet;

        /** A filter's value, never null ("or" would clash with Qute's or operator). */
        public String val(String v) {
            return v == null ? "" : v;
        }

        /** The query string of these filters without the kind, for the kind tabs (each tab sets its own). */
        String queryWithoutKind() {
            String keep = kind;
            kind = null;
            try {
                return query();
            } finally {
                kind = keep;
            }
        }

        /** The query string of these filters (without paging or entry), for links that keep them. */
        String query() {
            StringBuilder s = new StringBuilder();
            add(s, "q", q);
            add(s, "who", who);
            add(s, "area", area);
            add(s, "kind", kind);
            add(s, "period", period);
            add(s, "from", from);
            add(s, "to", to);
            add(s, "object", object);
            add(s, "address", address);
            add(s, "vs", vs);
            add(s, "quiet", quiet);
            return s.toString();
        }

        private static void add(StringBuilder s, String k, String v) {
            if (v != null && !v.isEmpty()) {
                s.append(s.isEmpty() ? "" : "&").append(k).append('=').append(java.net.URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        }
    }

    /**
     * A row; {@code dayHeader} the day's line above its first row ("Today, 24 Dec · 13 entries"), else {@code null};
     * {@code confirmed} when the password confirmation that guarded it is folded into it.
     */
    public record Row(long id, String day, String time, String who, boolean whoMuted, String address, String kind, String kindClass,
            String sentence, boolean selected, String dayHeader, String object, String objectLink, boolean confirmed,
            boolean objectGone) {}

    @Inject
    io.radiusward.console.vservers.VirtualServers servers;

    @Inject
    io.radiusward.console.vservers.NasClients nasClients;

    /** What exists now, asked once per page: a link to a deleted object would open "no such …". */
    final class Existing {
        private java.util.Set<String> vservers;
        private final Map<String, java.util.Set<String>> nas = new java.util.HashMap<>();

        boolean exists(AuditEntry e) {
            switch (e.objectType() == null ? "" : e.objectType()) {
                case "virtual server" -> {
                    if (vservers == null) {
                        io.radiusward.console.vservers.VirtualServers.Reading r = servers.all();
                        vservers = r.ok() ? r.servers().stream().map(io.radiusward.console.vservers.VirtualServers
                                .VirtualServer::name).collect(java.util.stream.Collectors.toSet()) : null;
                    }
                    return vservers == null || vservers.contains(e.objectId()); // not known: link as before
                }
                case "NAS client" -> {
                    if (e.vserver() == null) {
                        return true;
                    }
                    java.util.Set<String> names = nas.computeIfAbsent(e.vserver(), vs -> {
                        io.radiusward.console.vservers.NasClients.Listing l = nasClients.of(vs);
                        return l == null || !l.ok() ? null : l.entries().stream()
                                .map(io.radiusward.console.vservers.NasClients.Entry::name)
                                .collect(java.util.stream.Collectors.toSet());
                    });
                    return names == null || names.contains(e.objectId());
                }
                default -> {
                    return true;
                }
            }
        }
    }

    /** The filters with "Hide sign-ins" switched. */
    static String quietToggle(Filters f) {
        String keep = f.quiet;
        f.quiet = "true".equals(keep) ? null : "true";
        try {
            return f.query();
        } finally {
            f.quiet = keep;
        }
    }

    /** Whether confirmation {@code c} is for {@code action}: it names no object, or the action's object. */
    static boolean guards(AuditEntry c, AuditEntry action) {
        String said = c.sentence().replaceFirst("^Confirmed the password( for a dangerous action| to )?", "");
        if (said.isBlank() || action.objectId() == null) {
            return true;
        }
        return java.util.regex.Pattern.compile("(^|\\W)" + java.util.regex.Pattern.quote(action.objectId()) + "(\\W|$)")
                .matcher(said).find();
    }

    /** "Confirmed the password …": shown on the row of the action it guarded, not as a row of its own. */
    static boolean isConfirmation(AuditEntry e) {
        return e.kind() == AuditEntry.Kind.SECURITY && e.sentence() != null
                && e.sentence().startsWith("Confirmed the password");
    }

    public record Detail(String field, String value, String before, String after) {}

    public record Panel(long id, String title, String kind, String kindClass, String by, String byLink, String address,
            String when, String object, String objectLink, String area, List<Detail> details, boolean diff, String whoLink,
            String addressLink, String objectFilterLink, String objectKind, Long undoneBy, String undoneAt) {}

    /** Whether {@code later} reverses {@code earlier}: the same object, every value back from what it was set to. */
    static boolean undoes(AuditEntry earlier, AuditEntry later) {
        if (earlier.details().isEmpty() || !earlier.details().keySet().equals(later.details().keySet())
                || !java.util.Objects.equals(earlier.objectId(), later.objectId())) {
            return false;
        }
        for (Map.Entry<String, String> d : earlier.details().entrySet()) {
            String[] was = d.getValue().split(" → ", -1);
            String[] now = later.details().get(d.getKey()).split(" → ", -1);
            if (was.length != 2 || now.length != 2 || !was[0].equals(now[1]) || !was[1].equals(now[0])) {
                return false;
            }
        }
        return true;
    }

    public record Who(String value, String label) {}

    @Inject
    io.radiusward.console.ViewerZone viewer;

    @Inject
    @Location("audit")
    Template page;

    @Inject
    AuditLog audit;

    @Inject
    ConsoleUsers users;

    @Inject
    SecurityIdentity identity;

    @Context
    HttpServerRequest request;

    @GET
    public TemplateInstance list(@BeanParam Filters f, @QueryParam("before") Long before, @QueryParam("entry") Long entry,
            @QueryParam("n") Integer n) {
        return render(f, before, entry, null, before == null || n == null || n < 1 ? 1 : n);
    }

    /** The filtered entries as CSV; recorded in the audit log itself. */
    @POST
    @Path("export")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object export(
            @FormParam("q") String q,
            @FormParam("who") String who,
            @FormParam("area") String area,
            @FormParam("kind") String kind,
            @FormParam("period") String period,
            @FormParam("from") String from,
            @FormParam("to") String to,
            @FormParam("object") String object,
            @FormParam("address") String address,
            @FormParam("vs") String vs,
            @FormParam("quiet") String quiet) {
        Filters f = new Filters();
        f.vs = vs;
        f.quiet = quiet;
        f.q = q;
        f.who = who;
        f.area = area;
        f.kind = kind;
        f.period = period;
        f.from = from;
        f.to = to;
        f.object = object;
        f.address = address;
        AuditLog.Query query = query(f, EXPORT_MAX + 1);
        long n = audit.count(query, EXPORT_MAX + 1);
        if (n > EXPORT_MAX) {
            return render(f, null, null, "That is more than " + String.format(Locale.ENGLISH, "%,d", EXPORT_MAX) + " entries; an export holds at most " + EXPORT_MAX
                    + ". Choose a shorter period or a narrower filter.");
        }
        List<AuditLog.Stored> rows = audit.search(query);
        Map<String, String> words = filterWords(f);
        Instant now = Instant.now();
        String clientAddress = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        audit.record(new AuditEntry(now, identity.getPrincipal().getName(), clientAddress, AuditEntry.Kind.SECURITY, "Audit log",
                null, null, null, "Exported " + rows.size() + (rows.size() == 1 ? " audit entry" : " audit entries") + " as CSV" + describe(words), words));
        StreamingOutput csv = out -> {
            Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            w.write("id,at_utc,actor,address,kind,area,object_type,object_id,sentence\n");
            for (AuditLog.Stored s : rows) {
                AuditEntry e = s.entry();
                w.write(String.join(",", Long.toString(s.id()), CSV_TIME.format(e.at().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)), cell(e.actor()),
                        cell(e.actorAddress()), e.kind().column(), cell(e.area()), cell(e.objectType()), cell(e.objectId()),
                        cell(e.sentence())));
                w.write('\n');
            }
            w.flush();
        };
        String name = "audit-" + now.atZone(java.time.ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm'Z'")) + ".csv";
        return Response.ok(csv, "text/csv; charset=UTF-8").header("Content-Disposition", "attachment; filename=\"" + name + "\"").build();
    }

    /** A CSV cell: quoted when needed; a leading =, +, - or @ is defused so spreadsheets don't run it as a formula. */
    static String cell(String v) {
        if (v == null) {
            return "";
        }
        String s = !v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 ? "'" + v : v;
        return s.matches(".*[\",\\n\\r].*") ? '"' + s.replace("\"", "\"\"") + '"' : s;
    }

    /**
     * The filters an export used, in plain words, only those that were set: label → value, e.g. kind → "Security",
     * period → "last 7 days", search → "otto".
     */
    Map<String, String> filterWords(Filters f) {
        Map<String, String> w = new LinkedHashMap<>();
        TABS.stream().filter(t -> !t.key().isEmpty() && t.key().equals(f.kind)).findFirst().ifPresent(t -> w.put("kind", t.label()));
        String period = switch (f.val(f.period)) {
            case "today" -> "today";
            case "7d" -> "last 7 days";
            case "30d" -> "last 30 days";
            case "90d" -> "last 90 days";
            case "400d" -> "last 400 days";
            case "range" -> range(f);
            default -> null;
        };
        if (period != null) {
            w.put("period", period);
        }
        if (!f.val(f.who).isEmpty()) {
            w.put("who", AuditLog.Query.FAILED.equals(f.who) ? "failed sign-ins" : f.who);
        }
        if (!f.val(f.area).isEmpty()) {
            w.put("area", f.area);
        }
        if (!f.val(f.object).isEmpty()) {
            w.put("about", f.object);
        }
        if (!f.val(f.address).isEmpty()) {
            w.put("from address", f.address);
        }
        if (!f.val(f.q).isBlank()) {
            w.put("search", "\"" + f.q.strip() + "\"");
        }
        return w;
    }

    /** "from 14 Dec 2026, 09:30 to 14 Dec 2026, 21:00 (Europe/Prague)", in the viewer's zone. */
    private String range(Filters f) {
        Instant from = moment(f.from, false);
        Instant to = moment(f.to, true);
        DateTimeFormatter shown = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);
        String a = from == null ? "the start" : from.atZone(viewer.zone()).format(shown);
        String b = to == null ? "now" : to.minusSeconds(60).atZone(viewer.zone()).format(shown);
        return "from " + a + " to " + b + " (" + viewer.zone().getId() + ")";
    }

    private static String describe(Map<String, String> words) {
        return words.isEmpty() ? "" : " (filter: " + String.join(", ", words.values()) + ")";
    }

    AuditLog.Query query(Filters f, int limit) {
        Set<AuditEntry.Kind> kinds = TABS.stream().filter(t -> t.key().equals(f.val(f.kind))).findFirst().map(Tab::kinds).orElse(Set.of());
        Instant now = Instant.now();
        Instant from = null;
        Instant to = null;
        LocalDate today = now.atZone(viewer.zone()).toLocalDate();
        switch (f.val(f.period)) {
            case "today" -> from = today.atStartOfDay(viewer.zone()).toInstant();
            case "7d" -> from = now.minus(Duration.ofDays(7));
            case "30d" -> from = now.minus(Duration.ofDays(30));
            case "90d" -> from = now.minus(Duration.ofDays(90));
            case "400d" -> from = now.minus(Duration.ofDays(400));
            case "range" -> {
                from = moment(f.from, false);
                to = moment(f.to, true);
            }
            default -> {}
        }
        Set<AuditEntry.Kind> chosen = kinds.isEmpty() && "true".equals(f.quiet) // "Hide sign-ins": every kind but those
                ? EnumSet.complementOf(EnumSet.of(AuditEntry.Kind.SIGN_IN)) : kinds;
        return new AuditLog.Query(chosen.isEmpty() ? Set.of() : EnumSet.copyOf(chosen), f.who, f.area, f.object, f.address,
                f.q, from, to, null, limit, f.vs);
    }

    /**
     * A from/to field in the viewer's zone: a date and time ({@code 2026-12-14T09:30}) or, from older links, a date
     * alone. The end is inclusive: up to the end of its minute, or of its day.
     */
    private Instant moment(String text, boolean end) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            if (text.contains("T")) {
                java.time.LocalDateTime t = java.time.LocalDateTime.parse(text).truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
                return (end ? t.plusMinutes(1) : t).atZone(viewer.zone()).toInstant();
            }
            LocalDate d = LocalDate.parse(text);
            return (end ? d.plusDays(1) : d).atStartOfDay(viewer.zone()).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private TemplateInstance render(Filters f, Long before, Long entry, String notice) {
        return render(f, before, entry, notice, 1);
    }

    private TemplateInstance render(Filters f, Long before, Long entry, String notice, int first) {
        AuditLog.Query q = query(f, PAGE + 1).withLimit(PAGE + 1, before);
        List<AuditLog.Stored> found = audit.search(q);
        boolean more = found.size() > PAGE;
        List<AuditLog.Stored> shown = more ? found.subList(0, PAGE) : found;
        long total = audit.count(q, COUNT_CAP + 1);
        List<Row> rows = rows(shown, entry, q);
        String filterQuery = f.query();
        Panel panel = entry == null ? null : audit.get(entry).map(this::panel).orElse(null);
        List<Who> who = new ArrayList<>();
        who.add(new Who("", "Everyone"));
        for (String a : audit.actors()) {
            who.add(new Who(a, a.equals(AuditLog.Query.SYSTEM) ? a : a + state(a)));
        }
        who.add(new Who(AuditLog.Query.FAILED, "— failed sign-ins"));
        String offset = viewer.label(Instant.now());
        return page.data("keptDays", settings.duration(io.radiusward.console.settings.SettingsRegistry.AUDIT_KEEP).toDays())
                .data("rows", rows)
                .data("f", f)
                .data("tabs", TABS)
                .data("kindNow", f.val(f.kind))
                .data("who", who)
                .data("areas", audit.areas())
                .data("total", totalLabel(total))
                .data("entries", entries(totalLabel(total)))
                .data("shown", rows.size() + (before == null ? 0 : 0))
                .data("older", more ? shown.getLast().id() : null)
                .data("fetched", shown.size()) // folded confirmations count too: "1–50 of 380", as the other lists
                .data("firstNumber", first)
                .data("lastNumber", first + shown.size() - 1)
                .data("nextNumber", first + shown.size())
                .data("paged", before != null)
                .data("filterQuery", filterQuery)
                .data("tabQuery", f.queryWithoutKind())
                .data("quietToggle", quietToggle(f))
                .data("offset", offset)
                .data("panel", panel)
                .data("notice", notice);
    }

    /**
     * The page's rows: a password confirmation folded into the newer row of the same person it guarded (within two
     * minutes), and a line above each day's first row with that day's count.
     */
    private List<Row> rows(List<AuditLog.Stored> shown, Long selected, AuditLog.Query q) {
        Folded folded = fold(shown, filtered(q) ? confirmationsAround(shown) : List.of());
        List<Row> out = new ArrayList<>();
        Existing existing = new Existing();
        LocalDate previous = null;
        for (AuditLog.Stored s : folded.rows()) {
            LocalDate day = s.entry().at().atZone(viewer.zone()).toLocalDate();
            String header = day.equals(previous) ? null : dayHeader(day, q);
            previous = day;
            out.add(row(s, selected, header, folded.confirmed().contains(s.id()), existing));
        }
        return out;
    }

    /** Whether the view leaves out rows by what they are about, and so the password confirmations. */
    private static boolean filtered(AuditLog.Query q) {
        return !q.kinds().isEmpty() || java.util.stream.Stream.of(q.object(), q.area(), q.text(), q.vserver())
                .anyMatch(v -> v != null && !v.isEmpty());
    }

    /**
     * The confirmations of the same people around the rows shown: a filtered view (one object's history, one area)
     * leaves them out, as they are about the person. They are folded in without being shown.
     */
    private List<AuditLog.Stored> confirmationsAround(List<AuditLog.Stored> shown) {
        if (shown.isEmpty()) {
            return List.of();
        }
        Instant from = shown.getLast().entry().at().minusSeconds(CONFIRMS_WITHIN);
        Instant to = shown.getFirst().entry().at().plusSeconds(1);
        List<Long> ids = shown.stream().map(AuditLog.Stored::id).toList();
        return shown.stream().map(s -> s.entry().actor()).filter(java.util.Objects::nonNull).distinct()
                .flatMap(who -> audit.search(new AuditLog.Query(EnumSet.of(AuditEntry.Kind.SECURITY), who, null, null, null,
                        "Confirmed the password", from, to, null, 500)).stream())
                .filter(c -> !ids.contains(c.id()) && isConfirmation(c.entry())).toList();
    }

    /** The rows left once each confirmation is folded into the row it guarded, and the ids of those rows. */
    record Folded(List<AuditLog.Stored> rows, Set<Long> confirmed) {}

    /** {@code shown} with its confirmations folded; {@code around}: more of them, which are never rows themselves. */
    static Folded fold(List<AuditLog.Stored> shown, List<AuditLog.Stored> around) {
        List<AuditLog.Stored> all = new ArrayList<>(shown);
        all.addAll(around);
        if (!around.isEmpty()) {
            all.sort(java.util.Comparator.comparingLong(AuditLog.Stored::id).reversed());
        }
        List<AuditLog.Stored> kept = new ArrayList<>();
        Set<Long> confirmed = new java.util.HashSet<>();
        for (AuditLog.Stored s : all) { // newest first: the action comes before the confirmation that allowed it
            AuditLog.Stored guarded = isConfirmation(s.entry()) ? guarded(s.entry(), kept, confirmed) : null;
            if (guarded != null) {
                confirmed.add(guarded.id());
            } else if (!around.contains(s)) {
                kept.add(s);
            }
        }
        return new Folded(kept, confirmed);
    }

    /**
     * The row confirmation {@code c} allowed: the very next action of the same person, within two minutes, and about
     * what it names when it names something ("to delete virtual server rv-save-vs"); never one further on.
     */
    private static AuditLog.Stored guarded(AuditEntry c, List<AuditLog.Stored> newer, Set<Long> confirmed) {
        for (AuditLog.Stored next : newer.reversed()) {
            AuditEntry action = next.entry();
            if (Duration.between(c.at(), action.at()).toSeconds() > CONFIRMS_WITHIN) {
                return null;
            }
            if (java.util.Objects.equals(action.actor(), c.actor()) && !confirmed.contains(next.id())) {
                return guards(c, action) ? next : null;
            }
        }
        return null;
    }

    /** The line above a day's first row: the day, and how many entries of the view it has. */
    private String dayHeader(LocalDate day, AuditLog.Query q) {
        Instant start = day.atStartOfDay(viewer.zone()).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(viewer.zone()).toInstant();
        Instant from = q.from() != null && q.from().isAfter(start) ? q.from() : start;
        Instant to = q.to() != null && q.to().isBefore(end) ? q.to() : end;
        long n = audit.count(new AuditLog.Query(q.kinds(), q.who(), q.area(), q.object(), q.address(), q.text(),
                from, to, null, 0, q.vserver()), COUNT_CAP + 1);
        LocalDate today = LocalDate.now(viewer.zone());
        String name = day.equals(today) ? "Today, " : day.equals(today.minusDays(1)) ? "Yesterday, " : "";
        return name + day.format(java.time.format.DateTimeFormatter.ofPattern(name.isEmpty() ? "EEEE, d MMM" : "d MMM",
                java.util.Locale.ENGLISH)) + " · " + totalLabel(n) + " " + entries(totalLabel(n));
    }

    /** A password confirmation allows what the same person does within this many seconds. */
    private static final long CONFIRMS_WITHIN = 120;

    private Row row(AuditLog.Stored s, Long selected) {
        return row(s, selected, null, false, null);
    }

    private Row row(AuditLog.Stored s, Long selected, String header, boolean confirmed, Existing existing) {
        AuditEntry e = s.entry();
        boolean muted = e.actor() == null || AuditLog.Query.SYSTEM.equals(e.actor());
        return new Row(s.id(), e.at().atZone(viewer.zone()).format(ROW_DAY), e.at().atZone(viewer.zone()).format(ROW_TIME), e.actor() == null ? "— failed sign-in" : e.actor(), muted,
                e.actorAddress() == null ? "" : e.actorAddress(), e.kind().column(), kindClass(e.kind()), MacText.shown(e.sentence()),
                selected != null && selected == s.id(), header, e.objectId() == null ? "" : MacText.name(e.objectId()),
                "operator".equals(e.objectType()) && e.objectId() != null && users.find(e.objectId()).isPresent()
                        ? "/team?selected=" + e.objectId() : objectLink(e), confirmed,
                e.objectId() != null && existing != null && objectLink(e) != null && !existing.exists(e));
    }

    static String kindClass(AuditEntry.Kind k) {
        return switch (k) {
            case CHANGE -> "accent";
            case ACTION -> "ok";
            case SECURITY -> "warn";
            case DELETE -> "bad";
            case SIGN_IN -> "";
        };
    }

    /** Where a virtual server or a NAS client of an entry is opened; {@code null} for other objects. */
    static String objectLink(AuditEntry e) {
        if (e.objectId() == null || e.kind() == AuditEntry.Kind.DELETE) {
            return null; // nothing to open once deleted
        }
        String id = java.net.URLEncoder.encode(e.objectId(), StandardCharsets.UTF_8);
        return switch (e.objectType() == null ? "" : e.objectType()) {
            case "virtual server" -> "/vservers/" + id;
            case "NAS client" -> "/nas?selected=" + id + (e.vserver() == null ? "" : "&vs="
                    + java.net.URLEncoder.encode(e.vserver(), StandardCharsets.UTF_8));
            default -> null;
        };
    }

    private Panel panel(AuditLog.Stored s) {
        AuditEntry e = s.entry();
        String esc = java.net.URLEncoder.encode(e.objectId() == null ? "" : e.objectId(), StandardCharsets.UTF_8);
        AuditLog.Stored undone = undoneBy(s);
        List<Detail> details = details(e.details());
        return new Panel(s.id(), MacText.shown(e.sentence()), e.kind().column(), kindClass(e.kind()),
                e.actor() == null ? "— failed sign-in" : e.actor(), member(e.actor()), e.actorAddress(), full(e), named(e),
                opened(e, esc), e.area(), details, details.stream().anyMatch(d -> d.before() != null),
                "/audit?who=" + (e.actor() == null ? AuditLog.Query.FAILED : e.actor()),
                e.actorAddress() == null ? null : "/audit?address=" + e.actorAddress(),
                e.objectId() == null ? null : "virtual server".equals(e.objectType()) ? "/audit?vs=" + esc // its NAS clients too
                        : "/audit?object=" + esc,
                e.objectType() == null || e.objectType().isBlank() ? "object" : e.objectType(),
                undone == null ? null : undone.id(), undone == null ? null : full(undone.entry()));
    }

    private String full(AuditEntry e) {
        return e.at().atZone(viewer.zone()).format(FULL);
    }

    /** The page of team member {@code name}; null when there is none, as for the system or a failed sign-in. */
    private String member(String name) {
        return name == null || users.find(name).isEmpty() ? null : "/team?selected=" + name;
    }

    /** What the entry is about, in words: its type and name, a member's state after it. */
    private String named(AuditEntry e) {
        if (e.objectId() == null) {
            return "—";
        }
        return "operator".equals(e.objectType()) ? "member " + e.objectId() + state(e.objectId())
                : (e.objectType() == null ? "" : e.objectType() + " ") + MacText.name(e.objectId());
    }

    /** Where what it is about is opened: its page, or its history when it is gone; null when it has none. */
    private String opened(AuditEntry e, String esc) {
        String member = "operator".equals(e.objectType()) ? member(e.objectId()) : null;
        String link = member == null ? objectLink(e) : member;
        return link == null || member != null || new Existing().exists(e) ? link : "/audit?object=" + esc;
    }

    /** The values an entry changed: {@code xBefore} and {@code xAfter} side by side first, then the others. */
    static List<Detail> details(Map<String, String> of) {
        List<Detail> out = new ArrayList<>();
        Map<String, String> rest = new LinkedHashMap<>(of);
        for (String key : of.keySet()) {
            String base = key.endsWith("Before") ? key.substring(0, key.length() - "Before".length()) : "";
            if (!base.isEmpty() && rest.containsKey(base + "After")) {
                out.add(new Detail(base, null, rest.remove(key), rest.remove(base + "After")));
            }
        }
        rest.forEach((k, v) -> out.add(new Detail(words(k), v, null, null)));
        return out;
    }

    /** The first later entry that puts every value back; null for none. */
    private AuditLog.Stored undoneBy(AuditLog.Stored s) {
        AuditEntry e = s.entry();
        if (e.objectId() == null || e.details().isEmpty()) {
            return null;
        }
        List<AuditLog.Stored> later = audit.search(new AuditLog.Query(Set.of(), null, null, e.objectId(), null, null,
                e.at(), null, null, 200));
        return later.reversed().stream().filter(l -> l.id() > s.id() && undoes(e, l.entry())).findFirst().orElse(null);
    }

    /**
     * How an operator named in the log stands now: "" if it exists, " (deleted)" if it was deleted in the console and
     * can still be restored, " (gone)" if it no longer exists at all (purged, removed outside the console, or a name
     * that never logged in).
     */
    String state(String name) {
        return users.find(name)
                .map(a -> a.status() == io.radiusward.console.operator.Account.Status.DELETED ? " (deleted)" : "")
                .orElse(" (gone)");
    }

    /** "entry" for exactly one, otherwise "entries". */
    static String entries(String totalLabel) {
        return totalLabel.equals("1") ? "entry" : "entries";
    }

    /** "318", "9,999", or "10,000+" when the count was cut short. */
    static String totalLabel(long counted) {
        return counted > COUNT_CAP
                ? String.format(Locale.ENGLISH, "%,d+", COUNT_CAP)
                : String.format(Locale.ENGLISH, "%,d", counted);
    }

    /** "lockedUntil" → "locked until". */
    static String words(String key) {
        return key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    }
}
