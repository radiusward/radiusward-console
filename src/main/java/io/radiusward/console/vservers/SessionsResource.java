/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Operators;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Active sessions (the mockup sessions.html): who is online, searched and filtered, one opened beside the list with
 * its user's last login; that session ended with a Disconnect-Request, your password confirmed. Change of
 * authorization and acting on every matching session come later.
 */
@Path("/sessions")
@RolesAllowed(Roles.VIEWER)
public class SessionsResource {

    @Inject
    Sessions sessions;

    @Inject
    Realms realms;

    @Inject
    NasNames names;

    @Inject
    VirtualServers servers;

    @Inject
    Operators operators;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @jakarta.ws.rs.core.Context
    io.vertx.core.http.HttpServerRequest request;

    @Inject
    @Location("sessions")
    Template page;

    @Inject
    @Location("session-disconnect")
    Template confirm;

    @Inject
    @Location("session-change")
    Template change;

    @Inject
    SessionCoa coa;

    @Inject
    BulkCoa bulk;

    @Inject
    io.radiusward.console.bulk.BulkRuns runs;

    @Inject
    @Location("sessions-bulk")
    Template bulkPage;

    @Inject
    @Location("sessions-bulk-run")
    Template runPage;

    @Inject
    NasClients nasClients;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance list(@QueryParam("q") String q, @QueryParam("vs") String vs, @QueryParam("nas") String nas,
            @QueryParam("started") String started, @QueryParam("page") Integer pageNumber,
            @QueryParam("selected") String selected, @QueryParam("done") String done,
            @QueryParam("problem") String problem, @QueryParam("sort") String sort, @QueryParam("ssid") String ssid,
            @QueryParam("via") String via, @QueryParam("quiet") String quiet, @QueryParam("big") String big) {
        Sessions.Filter f = new Sessions.Filter(q, vs, nas, started, pageNumber == null ? 0 : pageNumber, sort, ssid,
                via, "true".equals(quiet), "true".equals(big));
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        Map<Integer, String> nasNames = nasNames(names);
        Sessions.Page p = sessions.read(f, Times.zone(), nasNames);
        Sessions.Session chosen = selected == null ? null : sessions.one(selected, nasNames);
        return page.data("p", p)
                .data("f", f)
                .data("chosen", chosen)
                .data("lastLogin", chosen == null ? null : sessions.lastLogin(chosen))
                .data("selectedGone", selected != null && chosen == null)
                .data("virtualServers", names)
                // the type-ahead's first names in the page; the rest as the admin types (GET /sessions/nas-names)
                .data("nasNames", new java.util.TreeSet<>(nasNames.values()).stream().limit(NAS_IN_PAGE).toList())
                .data("operator", identity.hasRole(Roles.OPERATOR))
                .data("canDisconnect", realms.canDisconnect())
                .data("canClose", chosen != null && gone(chosen.key()))
                .data("done", done)
                .data("problem", problem)
                .data("query", query(f, null))
                .data("unsorted", query(new Sessions.Filter(f.q(), f.vs(), f.nas(), f.started(), 0, "", f.ssid(),
                        f.via(), f.quiet(), f.big()), null))
                .data("chips", chips(f))
                .data("ssidOff", query(new Sessions.Filter(f.q(), f.vs(), f.nas(), f.started(), 0, f.sort(), "",
                        f.via(), f.quiet(), f.big()), null))
                .data("quiet", sessions.quiet(f.vs()))
                .data("filtered", narrowed(f))
                .data("sinks", sinkHealth.read())
                .data("olderQuery", query(f, f.page() + 1))
                // past the end, Newer goes straight to the last page with sessions, not one empty page back
                .data("newerQuery", f.page() == 0 ? null : query(f, Math.min(f.page() - 1,
                        (int) Math.max(0, (p.total() - 1) / Sessions.PAGE))))
                .data("narrowed", narrowed(f))
                .data("filterWords", words(f))
                .data("filterParts", parts(f, true, nasNames.values()))
                .data("asOf", Times.clock(Instant.now()))
                // where they are, when the list is not filtered yet and nothing is open beside it
                .data("summary", narrowed(f) || chosen != null || f.page() > 0 ? null : sessions.summary(nasNames))
                .data("online", narrowed(f) ? sessions.online() : -1)
                .data("rate", bulk.rate());
    }

    /** The open sessions the filters choose, as CSV: at most {@value Sessions#EXPORT_MAX}. */
    @GET
    @Path("/export")
    @Produces("text/csv")
    public Response export(@QueryParam("q") String q, @QueryParam("vs") String vs, @QueryParam("nas") String nas,
            @QueryParam("started") String started, @QueryParam("ssid") String ssid, @QueryParam("via") String via,
            @QueryParam("quiet") String quiet, @QueryParam("big") String big) {
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        Sessions.Page p = sessions.read(new Sessions.Filter(q, vs, nas, started, 0, "", ssid, via,
                        "true".equals(quiet), "true".equals(big)), Times.zone(),
                nasNames(names),
                Sessions.EXPORT_MAX);
        if (p.off() || p.problem() != null) {
            return Response.status(503).type(MediaType.TEXT_PLAIN)
                    .entity(p.off() ? "no accounting database configured" : p.problem()).build();
        }
        return Response.ok(Sessions.csv(p.sessions()))
                .type("text/csv; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"active-sessions.csv\"")
                .header("Cache-Control", "no-store")
                .build();
    }

    // ---- Close in radiusward: a session its NAS no longer has (ADR 0082) ----

    /** How long a NAS's "no such session" (or its silence) makes a close available for that session. */
    static final java.time.Duration GONE_FOR = java.time.Duration.ofMinutes(15);

    /** Sessions whose NAS answered a Disconnect with Error-Cause 503, or not at all: when, by key. */
    private final Map<String, Instant> gone = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether the NAS of {@code key} said, in the last {@link #GONE_FOR}, that it has no such session. */
    boolean gone(String key) {
        Instant at = gone.get(key);
        if (at != null && at.plus(GONE_FOR).isBefore(Instant.now())) {
            gone.remove(key, at);
            return false;
        }
        return at != null;
    }

    @Inject
    SinkHealth sinkHealth;

    @Inject
    @Location("session-close")
    Template closePage;

    @GET
    @Path("{key}/close")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Object confirmClose(@PathParam("key") String key) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        if (!gone(key)) {
            return back(key, "problem", "Disconnect it first: radiusward closes a session only after its NAS said it"
                    + " has no such session, or did not answer.");
        }
        return closePage(s, null);
    }

    @POST
    @Path("{key}/close")
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Object close(@PathParam("key") String key, @FormParam("confirmPassword") String password,
            @FormParam("code") String code) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        if (!gone(key)) {
            return back(key, "problem", "Disconnect it first: radiusward closes a session only after its NAS said it"
                    + " has no such session, or did not answer.");
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) {
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return closePage(s, password == null || password.isEmpty() ? null : "That password or code is not right.");
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        SessionCoa.Closed c = coa.close(actor, s);
        if (c.ok()) {
            gone.remove(key);
            return Response.seeOther(URI.create("/sessions?done=" + URLEncoder.encode(c.message(), StandardCharsets.UTF_8)))
                    .build();
        }
        return back(key, "problem", c.message());
    }

    private TemplateInstance closePage(Sessions.Session s, String problem) {
        return closePage.data("s", s)
                .data("problem", problem)
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    // ---- Disconnect: this one session ended on its NAS (ADR 0036) ----

    @GET
    @Path("{key}/disconnect")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Object confirmDisconnect(@PathParam("key") String key) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        return confirmPage(s, null);
    }

    @POST
    @Path("{key}/disconnect")
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Object disconnect(@PathParam("key") String key, @FormParam("confirmPassword") String password,
            @FormParam("code") String code) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) { // it ends someone's session: your password again
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return confirmPage(s, password == null || password.isEmpty() ? null
                        : "That password or code is not right.");
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        SessionCoa.Sent d = coa.disconnect(actor, s); // by its key: also behind a catch-all (ADR 0036, amended)
        if (d.gone()) {
            gone.put(key, Instant.now()); // its NAS has no such session: offer to close it in radiusward (ADR 0082)
        }
        return back(key, d.ok() ? "done" : "problem", d.message());
    }

    // ---- Change of authorization: this session, or every session of its user ----

    @GET
    @Path("{key}/change")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Object changeForm(@PathParam("key") String key) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        return changePage(s, "", "", "", "", "", false, null, null, null);
    }

    @POST
    @Path("{key}/change")
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Object change(@PathParam("key") String key, @FormParam("kind") String kind, @FormParam("value") String reviewed,
            @FormParam("vlan") String vlan, @FormParam("minutes") String minutes, @FormParam("down") String down, @FormParam("up") String up, @FormParam("custom") String custom,
            @FormParam("all") boolean all, @FormParam("send") boolean send, @FormParam("edit") boolean edit,
            @FormParam("confirmPassword") String password, @FormParam("code") String code) {
        Sessions.Session s = sessions.one(key, nasNames(virtualServerNames()));
        if (s == null) {
            return back(key, "problem", "That session has ended, or is not there.");
        }
        // the form has a field per choice; the review step sends the chosen one back as value
        String value = reviewed != null ? reviewed : "vlan".equals(kind) ? vlan : "timeout".equals(kind) ? minutes : null;
        if (edit) { // Back from the review: the form again, with what was typed
            return changePage(s, kind, value, down, up, custom, all, null, null, null);
        }
        SessionCoa.Attributes a = SessionCoa.attributes(kind, vendor(s), value, down, up, custom);
        if (a.problem() != null) {
            return changePage(s, kind, value, down, up, custom, all, a.problem(), null, null);
        }
        if (all && (s.user() == null || s.user().isEmpty())) {
            return changePage(s, kind, value, down, up, custom, false, "A session without a user name: this one only",
                    null, null);
        }
        if (!send) { // first the attributes as they will be sent
            return changePage(s, kind, value, down, up, custom, all, null, a.text(), null);
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) { // it changes someone's session: your password again
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return changePage(s, kind, value, down, up, custom, all, null, a.text(),
                        password == null || password.isEmpty() ? "Your password, to send it"
                                : "That password or code is not right.");
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        SessionCoa.Sent sent = coa.change(actor, s, a.text(), all);
        if (sent.fieldProblem() != null) {
            return changePage(s, kind, value, down, up, custom, all, sent.fieldProblem(), null, null);
        }
        return back(key, sent.ok() ? "done" : "problem", sent.message());
    }

    private TemplateInstance changePage(Sessions.Session s, String kind, String value, String down, String up,
            String custom, boolean all, String problem, String preview, String passwordProblem) {
        String vendor = vendor(s);
        return change.data("s", s)
                .data("lastLogin", sessions.lastLogin(s))
                .data("kind", kind == null ? "" : kind)
                .data("value", value == null ? "" : value)
                .data("down", down == null ? "" : down)
                .data("up", up == null ? "" : up)
                .data("custom", custom == null ? "" : custom)
                .data("all", all)
                .data("problem", problem)
                .data("preview", preview)
                .data("passwordProblem", passwordProblem)
                .data("vendor", vendor)
                .data("speedVendor", SessionCoa.speedVendor(vendor))
                .data("canSend", coa.available())
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    /** The vendor of the session's NAS entry ({@code nas.<name>.vendor}), {@code default} without one. */
    private String vendor(Sessions.Session s) {
        for (NasClients.Entry e : nasClients.of(s.virtualServer()).entries()) {
            if (e.name().equals(s.nas())) {
                return e.settings().getOrDefault("vendor", "default");
            }
        }
        return "default";
    }

    private TemplateInstance confirmPage(Sessions.Session s, String problem) {
        return confirm.data("s", s)
                .data("lastLogin", sessions.lastLogin(s))
                .data("problem", problem)
                .data("canDisconnect", coa.available())
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    private static Response back(String key, String what, String message) {
        return Response.seeOther(URI.create("/sessions?selected=" + URLEncoder.encode(key, StandardCharsets.UTF_8)
                + "&" + what + "=" + URLEncoder.encode(message == null ? "" : message, StandardCharsets.UTF_8)))
                .build();
    }

    private List<String> virtualServerNames() {
        List<String> names = new ArrayList<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> names.add(v.name()));
        }
        return names;
    }

    Map<Integer, String> nasNames(List<String> virtualServers) {
        return names.of(virtualServers);
    }

    static int nasId(String name, String id) {
        return NasNames.id(name, id);
    }

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(),
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.SESSION), address,
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.STEP_UP_AT));
    }

    /** The filters as a query string, with the page when not the first, for links that keep them. */
    /** The quick filters as {@code [label, on, query]}: one click on or off, the others kept; they combine. */
    static List<String[]> chips(Sessions.Filter f) {
        List<String[]> out = new ArrayList<>();
        String[][] all = {{"via", "wifi", "Wi‑Fi"}, {"via", "wired", "Wired"}, {"via", "virtual", "VPN"},
            {"started", "hour", "Started last hour"}, {"big", "true", "Over 1 GB"}, {"quiet", "true", "Quiet"}};
        Map<String, String> keep = new LinkedHashMap<>();
        for (String kv : query(f, null).split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0) {
                keep.put(kv.substring(0, eq), java.net.URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        for (String[] c : all) {
            boolean on = c[1].equals(keep.get(c[0]));
            Map<String, String> m = new LinkedHashMap<>(keep);
            m.put(c[0], on ? "" : c[1]);
            StringBuilder b = new StringBuilder();
            m.forEach((k, v) -> {
                if (!v.isEmpty()) {
                    b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v,
                            StandardCharsets.UTF_8));
                }
            });
            out.add(new String[] {c[2], on ? "on" : "", b.toString()});
        }
        return out;
    }

    static String query(Sessions.Filter f, Integer page) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("q", f.q());
        m.put("vs", f.vs());
        m.put("nas", f.nas());
        m.put("started", f.started());
        m.put("ssid", f.ssid());
        m.put("via", f.via());
        m.put("quiet", f.quiet() ? "true" : "");
        m.put("big", f.big() ? "true" : "");
        m.put("sort", f.sort());
        if (page != null && page > 0) {
            m.put("page", Integer.toString(page));
        }
        StringBuilder b = new StringBuilder();
        m.forEach((k, v) -> {
            if (!v.isEmpty()) {
                b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        });
        return b.toString();
    }

    // ---- every session a filter matches (notes/server-plan.md, C3) ----

    /** The filter in words, for the confirm page, the run's page and the audit log. */
    static String words(Sessions.Filter f) {
        return String.join(", ", parts(f, false, null));
    }

    static List<String> parts(Sessions.Filter f, boolean chips) {
        return parts(f, chips, null);
    }

    /**
     * The filter's parts in words, each on its own; as chips above the list, a search reads {@code search “x”}; with
     * {@code names}, a NAS name typed in part reads as the NAS clients it starts.
     */
    static List<String> parts(Sessions.Filter f, boolean chips, java.util.Collection<String> names) {
        List<String> parts = new ArrayList<>();
        if (!f.q().isEmpty()) {
            parts.add((chips ? "search \u201c" : "matching \u201c") + f.q() + "\u201d");
        }
        if (!f.vs().isEmpty()) {
            parts.add("virtual server " + f.vs());
        }
        if (!f.nas().isEmpty()) {
            parts.add(names == null ? "NAS client " + f.nas() : Sessions.nasWords(f.nas(), names));
        }
        if (!f.started().isEmpty()) {
            parts.add(f.started().equals("hour") ? "started in the last hour" : "started today");
        }
        if (!f.ssid().isEmpty()) {
            parts.add("SSID " + f.ssid());
        }
        if (!f.via().isEmpty()) {
            parts.add(switch (f.via()) {
                case "wifi" -> "on Wi‑Fi";
                case "wired" -> "wired";
                default -> "over VPN or PPP";
            });
        }
        if (f.quiet()) {
            parts.add("quiet over 10 m");
        }
        if (f.big()) {
            parts.add("over 1 GB");
        }
        return parts;
    }

    /** Whether the filter narrows the list: a bulk action never goes to every session at once. */
    static boolean narrowed(Sessions.Filter f) {
        return !f.q().isEmpty() || !f.vs().isEmpty() || !f.nas().isEmpty() || !f.started().isEmpty()
                || !f.ssid().isEmpty() || !f.via().isEmpty() || f.quiet() || f.big();
    }

    @GET
    @Path("bulk")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Object bulkForm(@QueryParam("q") String q, @QueryParam("vs") String vs, @QueryParam("nas") String nas,
            @QueryParam("started") String started, @QueryParam("action") String action,
            @QueryParam("ssid") String ssid, @QueryParam("via") String via, @QueryParam("quiet") String quiet,
            @QueryParam("big") String big) {
        Sessions.Filter f =
                new Sessions.Filter(q, vs, nas, started, 0, "", ssid, via, "true".equals(quiet), "true".equals(big));
        if (!narrowed(f)) {
            return Response.seeOther(URI.create("/sessions?problem=" + URLEncoder.encode("Choose a filter first: a bulk"
                    + " action never goes to every session at once.", StandardCharsets.UTF_8))).build();
        }
        boolean change = "change".equals(action);
        // a change starts with its form (no preview yet); a Disconnect needs nothing chosen: its confirmation at once
        return bulkPage(f, change ? "change" : "disconnect", "", "", "", "", "", change ? null : "", null, null, null);
    }

    @POST
    @Path("bulk")
    @RolesAllowed(Roles.OPERATOR)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Object bulkStart(@FormParam("q") String q, @FormParam("vs") String vs, @FormParam("nas") String nas,
            @FormParam("started") String started, @FormParam("ssid") String ssid, @FormParam("via") String via,
            @FormParam("action") String action, @FormParam("kind") String kind,
            @FormParam("value") String reviewed, @FormParam("vlan") String vlan, @FormParam("minutes") String minutes,
            @FormParam("down") String down, @FormParam("up") String up, @FormParam("custom") String custom,
            @FormParam("send") boolean send, @FormParam("confirmPassword") String password,
            @FormParam("code") String code, @FormParam("confirmCount") String confirmCount,
            @FormParam("quiet") String quiet, @FormParam("big") String big) {
        // every part of the filter the list showed, so a bulk action reaches exactly the sessions it counted
        Sessions.Filter f =
                new Sessions.Filter(q, vs, nas, started, 0, "", ssid, via, "true".equals(quiet), "true".equals(big));
        if (!narrowed(f)) {
            return Response.seeOther(URI.create("/sessions")).build();
        }
        boolean change = "change".equals(action);
        String value = reviewed != null ? reviewed : "vlan".equals(kind) ? vlan : "timeout".equals(kind) ? minutes : null;
        Bulk b = bulk(f);
        String attributes = null;
        if (change) {
            SessionCoa.Attributes a = SessionCoa.attributes(kind, b.vendor(), value, down, up, custom);
            if (a.problem() != null) {
                return bulkPage(f, "change", kind, value, down, up, custom, null, a.problem(), null, null);
            }
            attributes = a.text();
        }
        if (!send) { // first the count and what will be sent
            return bulkPage(f, change ? "change" : "disconnect", kind, value, down, up, custom,
                    change ? attributes : "", null, null, null);
        }
        if (!countConfirmed(b.keys().size(), confirmCount)) {
            return bulkPage(f, change ? "change" : "disconnect", kind, value, down, up, custom,
                    change ? attributes : "", null, null, null, confirmCount == null || confirmCount.isBlank()
                            ? "Type the number of sessions, " + io.radiusward.console.Numbers.grouped(b.keys().size())
                                    + ", to confirm"
                            : "That is not " + io.radiusward.console.Numbers.grouped(b.keys().size())
                                    + ": the number of matching sessions changed, or a typo");
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) { // it changes or ends many sessions: your password again
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return bulkPage(f, change ? "change" : "disconnect", kind, value, down, up, custom,
                        change ? attributes : "", null, password == null || password.isEmpty() ? "Your password, to"
                                + " send it" : "That password or code is not right.", null);
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        BulkCoa.Started started2 = bulk.start(actor, attributes, words(f), f.vs().isEmpty() ? null : f.vs(), b.keys());
        if (started2.problem() != null) {
            return bulkPage(f, change ? "change" : "disconnect", kind, value, down, up, custom,
                    change ? attributes : "", null, null, started2.problem());
        }
        return Response.seeOther(URI.create("/sessions/bulk/" + started2.id())).build();
    }

    @GET
    @Path("bulk/{id}")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Object bulkRun(@PathParam("id") String id) {
        io.radiusward.console.bulk.BulkRun r = runs.find(id).orElse(null);
        if (r == null) {
            return Response.seeOther(URI.create("/sessions?problem=" + URLEncoder.encode("No such bulk action.",
                    StandardCharsets.UTF_8))).build();
        }
        return runPage.data("r", r).data("rate", bulk.rate()).data("started", Times.dayTime(r.startedAt()));
    }

    @POST
    @Path("bulk/{id}/stop")
    @RolesAllowed(Roles.OPERATOR)
    @Produces(MediaType.TEXT_HTML)
    public Response bulkStop(@PathParam("id") String id) {
        bulk.stop(id);
        return Response.seeOther(URI.create("/sessions/bulk/" + id)).build();
    }

    /** The sessions a filter matches now, and the vendor they share ({@code default} when they differ). */
    record Bulk(List<String> keys, boolean tooMany, String vendor, java.util.Set<String> vendors, boolean off,
            String problem) {}

    Bulk bulk(Sessions.Filter f) {
        List<String> vss = virtualServerNames();
        Map<Integer, String> names = nasNames(vss);
        Sessions.Matching m = sessions.matching(f, Times.zone(), names, BulkCoa.MAX);
        Map<String, String> vendorOf = new java.util.HashMap<>();
        for (String vs : vss) {
            nasClients.of(vs).entries().forEach(e -> vendorOf.put(e.name(), e.settings().getOrDefault("vendor",
                    "default")));
        }
        java.util.Set<String> vendors = new java.util.TreeSet<>();
        m.nasIds().forEach(id -> vendors.add(vendorOf.getOrDefault(names.get(id), "default")));
        boolean tooMany = m.keys().size() > BulkCoa.MAX;
        return new Bulk(tooMany ? List.of() : m.keys(), tooMany, vendors.size() == 1 ? vendors.iterator().next()
                : "default", vendors, m.off(), m.problem());
    }

    /** NAS names in the page for the type-ahead; beyond, fetched as the admin types. */
    static final int NAS_IN_PAGE = 50;

    /** The NAS client names that start with, then contain, {@code q}, ignoring case: at most 20, for the type-ahead. */
    @GET
    @Path("nas-names")
    @Produces(MediaType.APPLICATION_JSON)
    public List<String> nasNameSuggestions(@QueryParam("q") String q) {
        String lower = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        List<String> all = new java.util.TreeSet<>(nasNames(virtualServerNames()).values()).stream().toList();
        List<String> out = new ArrayList<>(all.stream().filter(n -> n.toLowerCase(java.util.Locale.ROOT).startsWith(lower))
                .limit(20).toList());
        all.stream().filter(n -> !out.contains(n) && n.toLowerCase(java.util.Locale.ROOT).contains(lower))
                .limit(20 - out.size()).forEach(out::add);
        return out;
    }

    /** Above this many sessions, a bulk action asks for their number typed, as a second look at the scale. */
    static final int TYPE_THE_COUNT = 1_000;

    /** Whether {@code typed} confirms {@code count} sessions: not asked up to {@link #TYPE_THE_COUNT}. */
    static boolean countConfirmed(int count, String typed) {
        return count <= TYPE_THE_COUNT || String.valueOf(count).equals(typed == null ? "" : typed.trim().replace(",", ""));
    }

    private TemplateInstance bulkPage(Sessions.Filter f, String action, String kind, String value, String down,
            String up, String custom, String preview, String problem, String passwordProblem, String startProblem) {
        return bulkPage(f, action, kind, value, down, up, custom, preview, problem, passwordProblem, startProblem, null);
    }

    private TemplateInstance bulkPage(Sessions.Filter f, String action, String kind, String value, String down,
            String up, String custom, String preview, String problem, String passwordProblem, String startProblem,
            String countProblem) {
        Bulk b = bulk(f);
        return bulkPage.data("f", f)
                .data("words", words(f))
                .data("action", action)
                .data("count", b.keys().size())
                .data("tooMany", b.tooMany())
                .data("max", BulkCoa.MAX)
                .data("vendor", b.vendor())
                .data("vendors", String.join(", ", b.vendors()))
                .data("speedVendor", SessionCoa.speedVendor(b.vendor()))
                .data("kind", kind == null ? "" : kind)
                .data("value", value == null ? "" : value)
                .data("down", down == null ? "" : down)
                .data("up", up == null ? "" : up)
                .data("custom", custom == null ? "" : custom)
                .data("preview", preview)
                .data("problem", problem)
                .data("passwordProblem", passwordProblem)
                .data("startProblem", startProblem != null ? startProblem : b.problem())
                .data("off", b.off())
                .data("canSend", coa.available())
                .data("rate", bulk.rate())
                .data("seconds", (b.keys().size() + bulk.rate() - 1) / bulk.rate())
                .data("back", query(f, null))
                .data("typeCount", b.keys().size() > TYPE_THE_COUNT)
                .data("countProblem", countProblem)
                .data("stepUp", !actor().stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }
}
