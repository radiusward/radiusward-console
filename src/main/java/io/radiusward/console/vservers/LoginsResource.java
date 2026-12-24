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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Login log (the mockup logins.html): every login the RADIUS servers decided, searchable and filtered, one opened
 * beside the list with what came before it. First version: what the authentication log records today (the mockup's
 * answering server, method, store and group, and traces need server changes).
 */
@Path("/logins")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class LoginsResource {

    @Inject
    LoginLog log;

    @Inject
    VirtualServers servers;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    @Location("logins")
    Template page;

    @Inject
    @Location("login-trace")
    Template tracePage;

    @Inject
    Traces traces;

    @Inject
    io.radiusward.console.operator.Operators operators;

    @Inject
    io.vertx.core.http.HttpServerRequest request;

    @GET
    public TemplateInstance list(@QueryParam("q") String q, @QueryParam("vs") String vs, @QueryParam("nas") String nas,
            @QueryParam("kind") String kind, @QueryParam("result") String result, @QueryParam("reason") String reason,
            @QueryParam("window") String window, @QueryParam("from") String from, @QueryParam("to") String to,
            @QueryParam("before") Long before, @QueryParam("selected") Long selected,
            @QueryParam("traceDone") String traceDone, @QueryParam("traceProblem") String traceProblem,
            @QueryParam("why") String why, @QueryParam("ssid") String ssid, @QueryParam("user") String user,
            @QueryParam("group") String group, @QueryParam("device") String device, @QueryParam("gsort") String gsort,
            @QueryParam("gpage") Integer gpage, @QueryParam("was") String was, @QueryParam("ingroup") String inGroup,
            @QueryParam("gave") String gave) {
        LoginLog.Filter f = new LoginLog.Filter(q, vs, nas, kind, result, reason, window, local(from), local(to), before,
                why, ssid, user, "true".equals(group), device, gsort, gpage == null ? 0 : gpage, inGroup, gave);
        LoginLog.Page p = log.read(f, Times.zone());
        LoginLog.Login chosen = selected == null ? null : log.one(selected);
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        Map<String, String> keep = queryMap(f, null, from, to);
        return page.data("p", p)
                .data("f", f)
                .data("chips", chips(keep))
                .data("reasonOff", text(without(keep, "reason")))
                // Clear only when something narrows the list beyond its time
                .data("filtered", !(f.q() + f.vs() + f.nas() + f.kind() + f.result() + f.reason() + f.why() + f.ssid()
                        + f.user() + f.inGroup() + f.gave()).isEmpty())
                .data("ssidOff", text(without(keep, "ssid")))
                .data("userOff", text(without(keep, "user")))
                .data("deviceOff", text(without(keep, "device")))
                .data("inGroupOff", text(without(keep, "ingroup")))
                .data("gaveOff", text(without(keep, "gave")))
                .data("gaveText", LoginLog.Login.readable(f.gave())) // "8 h", as the table it came from says
                // a group's attempts: its own user, device, result and reason, not the page's
                .data("groupOff", text(withoutAll(keep, "group", "reason", "result", "user", "device", "gsort", "gpage")))
                .data("groupToggle", text(with(keep, "group", f.group() ? "" : "true")))
                .data("bars", bars(p.strip(), keep, f.window()))
                .data("barsWidth", p.strip() == null ? 0 : p.strip().bars().size() * 10)
                // the newest slice that has logins: the line under the strip never starts on an empty one
                .data("barsLastLabel", lastWithLogins(p.strip()))
                .data("session", chosen == null || !chosen.accepted() ? null : log.sessionOf(chosen))
                // after a bar was clicked: the window it came from, to step back out
                .data("wasText", "custom".equals(f.window()) && was != null && List.of("hour", "today", "7d").contains(was)
                        ? (was.equals("hour") ? "last hour" : was.equals("today") ? "today" : "7 days") : null)
                .data("wasQuery", text(withoutTime(keep, was)))
                .data("groupOlder", text(with(keep, "gpage", Integer.toString(f.groupPage() + 1))))
                .data("groupNewer", f.groupPage() == 0 ? null : text(with(keep, "gpage",
                        f.groupPage() == 1 ? "" : Integer.toString(f.groupPage() - 1))))
                .data("groupByLast", text(with(keep, "gsort", "last")))
                .data("groupByRepeats", text(with(keep, "gsort", "")))
                .data("groupFirst", (long) f.groupPage() * LoginLog.PAGE + 1)
                .data("groupLast", (long) f.groupPage() * LoginLog.PAGE + p.groups().size())
                .data("summaryLinks", summaryLinks(p.summary(), keep))
                .data("asOf", Times.clock(Instant.now()))
                .data("chosen", chosen)
                .data("before", chosen == null ? null : log.before(chosen))
                .data("virtualServers", names)
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("query", query(f, null, from, to))
                .data("olderQuery", p.logins().isEmpty() ? "" : query(f, p.logins().getLast().id(), from, to))
                .data("fromText", from == null ? "" : from)
                .data("toText", to == null ? "" : to)
                .data("traces", traces.running())
                .data("traceDone", traceDone)
                .data("traceProblem", traceProblem)
                .data("hereRaw", "/logins?" + query(f, null, from, to) + (chosen == null ? "" : "&selected=" + chosen.id()))
                .data("chosenTraces", chosen == null || chosen.user() == null ? List.of() : traces.loginsOf(chosen.user(), 10))
                .data("operator", identity.hasRole(Roles.OPERATOR))
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                // a device's or user's logins over the same time as this page
                .data("windowQuery", windowQuery(f, from, to))
                // "Test this login" leads back here, the login still open
                .data("hereEncoded", URLEncoder.encode("/logins?" + query(f, null, from, to)
                        + (chosen == null ? "" : "&selected=" + chosen.id()), StandardCharsets.UTF_8))
                .data("testVs", f.vs().isEmpty() ? (names.contains("default") ? "default"
                        : names.isEmpty() ? null : names.getFirst()) : f.vs());
    }

    /** {@code window=…} (and its from and to when custom) for links that keep the page's time. */
    static String windowQuery(LoginLog.Filter f, String from, String to) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("window", f.window().equals("hour") ? "" : f.window());
        if (f.window().equals("custom")) {
            m.put("from", from == null ? "" : from);
            m.put("to", to == null ? "" : to);
        }
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> {
            if (!v.isEmpty()) {
                b.append('&').append(k).append('=').append(URLEncoder.encode(v,
                        StandardCharsets.UTF_8));
            }
        });
        return b.toString();
    }

    @GET
    @Path("export")
    @Produces("text/csv")
    public jakarta.ws.rs.core.Response export(@QueryParam("q") String q, @QueryParam("vs") String vs,
            @QueryParam("nas") String nas, @QueryParam("kind") String kind, @QueryParam("result") String result,
            @QueryParam("reason") String reason, @QueryParam("window") String window, @QueryParam("from") String from,
            @QueryParam("to") String to, @QueryParam("why") String why, @QueryParam("ssid") String ssid,
            @QueryParam("user") String user) {
        LoginLog.Filter f = new LoginLog.Filter(q, vs, nas, kind, result, reason, window, local(from), local(to), null,
                why, ssid, user, false);
        LoginLog.Page probe = log.read(f, Times.zone());
        if (probe.off() || probe.problem() != null) {
            return jakarta.ws.rs.core.Response.status(503).type(MediaType.TEXT_PLAIN)
                    .entity(probe.off() ? "no accounting database configured" : probe.problem()).build();
        }
        return jakarta.ws.rs.core.Response.ok(LoginLog.csv(log.export(f, Times.zone(), EXPORT_MAX)))
                .type("text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"logins.csv\"")
                .header("Cache-Control", "no-store")
                .build();
    }

    /** At most this many rows an export. */
    static final int EXPORT_MAX = 10_000;

    /** {@code from} and {@code to} as a datetime-local field sends them, in the viewer's zone. */
    private static Instant local(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalDateTime.parse(s).atZone(Times.zone()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The filters as a query string (with {@code before} for the next page), for links that keep them. */
    static String query(LoginLog.Filter f, Long before, String from, String to) {
        return text(queryMap(f, before, from, to));
    }

    static String text(Map<String, String> m) {
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        });
        return b.toString();
    }

    /**
     * The quick filters as {@code [label, on, query]}: one click turns one on or off, the others kept. A kind of
     * reject, a kind of login and a result are each one choice; they combine with each other.
     */
    static List<String[]> chips(Map<String, String> keep) {
        List<String[]> out = new ArrayList<>();
        for (String[] c : new String[][] {
            {"result", "accepted", "Accepted"},
            {"result", "rejected", "Rejected"},
            {"why", "password", "Wrong password"},
            {"why", "unknown", "Not in any store"},
            {"kind", "wifi", "Wi‑Fi"},
            {"kind", "wired", "Wired"},
            {"kind", "virtual", "VPN"},
            {"kind", "tacacs", "Network admin"},
            {"kind", "commands", "Commands"},
            {"result", "without-code", "No one-time code"}
        }) {
            boolean on = c[1].equals(keep.get(c[0]));
            Map<String, String> m = new LinkedHashMap<>(keep);
            m.put(c[0], on ? "" : c[1]);
            out.add(new String[] {c[2], on ? "on" : "", text(m)});
        }
        return out;
    }

    /** Each line of the summary with the link that lists its rejects, the page's time and virtual server kept. */
    static List<List<String[]>> summaryLinks(LoginLog.Summary s, Map<String, String> keep) {
        if (s == null) {
            return List.of(List.of(), List.of(), List.of());
        }
        List<List<String[]>> out = new ArrayList<>();
        for (List<LoginLog.Top> tops : List.of(s.reasons(), s.places(), s.who())) {
            List<String[]> col = new ArrayList<>();
            for (LoginLog.Top t : tops) {
                Map<String, String> m = new LinkedHashMap<>(keep);
                m.remove("why");
                m.putAll(t.filter());
                col.add(new String[] {t.label(), String.format(java.util.Locale.ROOT, "%,d", t.count()), text(m)});
            }
            out.add(col);
        }
        return out;
    }

    /** The filters with {@code window} back to {@code was}, its custom from and to dropped. */
    private static Map<String, String> withoutTime(Map<String, String> keep, String was) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.remove("from");
        m.remove("to");
        m.put("window", was == null || "hour".equals(was) ? "" : was);
        return m;
    }

    /** The label of the newest slice that has logins; empty without any. */
    static String lastWithLogins(LoginLog.Strip strip) {
        return strip == null ? "" : strip.bars().reversed().stream().filter(b -> b.total() > 0).findFirst()
                .map(LoginLog.Bar::label).orElse("");
    }

    private static Map<String, String> withoutAll(Map<String, String> keep, String... keys) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        for (String k : keys) {
            m.remove(k);
        }
        return m;
    }

    private static Map<String, String> with(Map<String, String> keep, String key, String value) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.put(key, value);
        return m;
    }

    private static final java.time.format.DateTimeFormatter LOCAL =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    /**
     * The strip's bars as {@code [x, accepted y, accepted height, rejected y, rejected height, label, query, mark]} in a
     * 30 units high strip, each a link that narrows the list to its slice (the window it came from kept, to step back
     * out); {@code mark}: the day or hour that starts at this bar, for the marks under the strip, else empty.
     */
    static List<String[]> bars(LoginLog.Strip strip, Map<String, String> keep, String window) {
        List<String[]> out = new ArrayList<>();
        if (strip == null || strip.isEmpty()) {
            return out;
        }
        int x = 0;
        java.time.ZoneId z = Times.zone();
        java.time.LocalDate today = java.time.LocalDate.now(z);
        java.time.LocalDate lastDay = null;
        for (LoginLog.Bar b : strip.bars()) {
            long hr = strip.height(b.rejected());
            long ha = b.total() == 0 ? 0 : Math.max(strip.height(b.total()) - hr, b.accepted() == 0 ? 0 : 1);
            Map<String, String> m = new LinkedHashMap<>(keep);
            m.remove("before");
            m.put("window", "custom");
            m.put("from", b.from().atZone(z).format(LOCAL));
            m.put("to", b.to().atZone(z).plusMinutes(b.to().getEpochSecond() % 60 == 0 ? 0 : 1).format(LOCAL));
            if (!"custom".equals(window)) {
                m.put("was", window); // "← 7 days" leads back out
            }
            java.time.ZonedDateTime at = b.from().atZone(z);
            String mark = "";
            if ("7d".equals(window) || "custom".equals(window)) {
                if (lastDay != null && !at.toLocalDate().equals(lastDay)) {
                    mark = at.toLocalDate().equals(today) ? "today"
                            : at.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH));
                }
            } else if ("today".equals(window) ? at.getHour() % 3 == 0 && at.getMinute() == 0 : at.getMinute() % 15 < 5) {
                mark = at.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
            }
            lastDay = at.toLocalDate();
            out.add(new String[] {Integer.toString(x), Long.toString(30 - hr - ha), Long.toString(ha),
                    Long.toString(30 - hr), Long.toString(hr), b.label(), text(m), mark});
            x += 10;
        }
        return out;
    }

    private static Map<String, String> without(Map<String, String> keep, String key) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.remove(key);
        return m;
    }

    static Map<String, String> queryMap(LoginLog.Filter f, Long before, String from, String to) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("q", f.q());
        m.put("vs", f.vs());
        m.put("nas", f.nas());
        m.put("kind", f.kind());
        m.put("result", f.result());
        m.put("reason", f.reason());
        m.put("why", f.why());
        m.put("ssid", f.ssid());
        m.put("user", f.user());
        m.put("device", f.device());
        m.put("ingroup", f.inGroup());
        m.put("gave", f.gave());
        m.put("gsort", f.groupSort());
        m.put("group", f.group() ? "true" : "");
        m.put("window", f.window().equals("hour") ? "" : f.window());
        if (f.window().equals("custom")) {
            m.put("from", from == null ? "" : from);
            m.put("to", to == null ? "" : to);
        }
        if (before != null) {
            m.put("before", Long.toString(before));
        }
        return m;
    }

    // ---- traces (ADR 0052, amended): start, stop, read ----

    private io.radiusward.console.operator.Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new io.radiusward.console.operator.Operators.Actor(identity.getPrincipal().getName(),
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.SESSION), address,
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.STEP_UP_AT));
    }

    /** Back to the Login log as it was left, and nowhere else. */
    private static String back(String back) {
        return back != null && back.matches("/logins(\\?[A-Za-z0-9_.~%&=:+\\-]*)?") ? back : "/logins";
    }

    private static jakarta.ws.rs.core.Response to(String back, String what, String message) {
        String b = back(back);
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(b + (b.contains("?") ? "&" : "?") + what + "="
                + URLEncoder.encode(message, StandardCharsets.UTF_8))).build();
    }

    /** Traces {@code user}'s next logins for 15 minutes, an hour or a day: operators and admins, the password again. */
    @jakarta.ws.rs.POST
    @Path("traces")
    @jakarta.annotation.security.RolesAllowed(Roles.OPERATOR)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public jakarta.ws.rs.core.Response startTrace(@jakarta.ws.rs.FormParam("user") String user,
            @jakarta.ws.rs.FormParam("duration") String duration, @jakarta.ws.rs.FormParam("reason") String reason,
            @jakarta.ws.rs.FormParam("confirmPassword") String password, @jakarta.ws.rs.FormParam("code") String code,
            @jakarta.ws.rs.FormParam("back") String back) {
        if (user == null || user.isBlank()) {
            return to(back, "traceProblem", "Whose logins to trace?");
        }
        io.radiusward.console.operator.Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) { // it records someone's logins: your password again
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return to(back, "traceProblem", password == null || password.isEmpty() ? "Your password, to start the trace"
                        : "That password or code is not right.");
            }
            actor = new io.radiusward.console.operator.Operators.Actor(actor.name(), actor.sessionHash(),
                    actor.address(), Instant.now());
        }
        String problem = traces.start(actor, user.trim(), duration, reason);
        return problem == null ? to(back, "traceDone", "Tracing the next logins of " + user.trim()
                + ": they appear here as they come") : to(back, "traceProblem", problem);
    }

    @jakarta.ws.rs.POST
    @Path("traces/{id}/stop")
    @jakarta.annotation.security.RolesAllowed(Roles.OPERATOR)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public jakarta.ws.rs.core.Response stopTrace(@jakarta.ws.rs.PathParam("id") String id,
            @jakarta.ws.rs.FormParam("whom") String whom, @jakarta.ws.rs.FormParam("back") String back) {
        String problem = traces.stop(actor(), id, whom == null ? id : whom);
        return problem == null ? to(back, "traceDone", "Stopped tracing " + (whom == null ? id : whom))
                : to(back, "traceProblem", problem);
    }

    /** One kept trace, with every step: who may read the log may read it. */
    @GET
    @Path("trace/{id}")
    public TemplateInstance trace(@jakarta.ws.rs.PathParam("id") long id, @QueryParam("back") String back) {
        Traces.Kept k = traces.one(id);
        if (k == null) {
            throw new jakarta.ws.rs.NotFoundException();
        }
        // an EAP login: every round of its conversation, in order
        List<Traces.Kept> rounds = k.conversation() == null ? List.of(k) : traces.conversation(k.conversation());
        if (rounds.isEmpty()) {
            rounds = List.of(k);
        }
        Traces.Login login = Traces.logins(rounds.reversed()).getFirst();
        StringBuilder text = new StringBuilder();
        for (Traces.Kept r : rounds) {
            text.append(rounds.size() > 1 ? "Round " + r.round() + " · " : "").append(r.text()).append('\n');
        }
        return tracePage.data("t", rounds.getLast())
                .data("rounds", rounds)
                .data("login", login)
                .data("first", rounds.getFirst())
                .data("copyText", text.toString())
                .data("back", back(back));
    }
}
