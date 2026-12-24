/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.session.SessionMechanism;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Virtual servers (ADR 0074 on the server): the list and each one's General, NAS clients, Authentication and
 * Accounting tabs (VS1); and, for admins, New, the "created" page with a catch-all's secret once, Edit, closing a port
 * it moved away from, and Delete with what it stops (VS2). Those of the servers' configuration file stay read-only.
 * Opening one never changes the top bar's scope.
 */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServersResource {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,30}");

    /** The tabs of a virtual server, as the mockups have them. */
    public record Tab(String key, String label, String path) {}

    static final List<Tab> TABS = List.of(
            new Tab("general", "General", ""),
            new Tab("nas", "NAS clients", "/nas"),
            new Tab("auth", "Authentication", "/auth"),
            new Tab("authz", "Authorization", "/authz"),
            new Tab("acct", "Accounting", "/acct"));

    private static final Map<String, String> DONE = Map.of(
            "saved", "Saved. The servers apply it within seconds, without a restart.",
            "unchanged", "Nothing to save: it is as it was.",
            "auth", "Saved. The servers decide logins with it within seconds, without a restart.",
            "limits", "Saved. The servers count and apply it within seconds, without a restart.",
            "closed", "The old port is closed on the RADIUS server this console talks to; the other RADIUS servers close"
                    + " it at their next check, within seconds.",
            "overlap", "The overlap has ended: only the new secret is accepted from now on.",
            "token-overlap", "The overlap has ended: only the new API token is accepted from now on.");

    /** The vendor profiles the Add form offers; another one an entry has stays selectable. */
    static final List<String> VENDORS =
            List.of("cisco", "aruba", "juniper", "mikrotik", "huawei", "ruckus", "meraki", "ubiquiti");

    @Inject
    VirtualServers servers;

    @Inject
    Certificates certificates;

    @Inject
    VirtualServerWrites writes;

    @Inject
    ShownOnce shownOnce;

    @Inject
    NasClients nasClients;

    @Inject
    VirtualServerAccounting accounting;

    @Inject
    SinkHealth sinkHealth;

    @Inject
    @Location("vserver-nas-form")
    Template nasFormPage;

    @Inject
    @Location("vserver-nas-device")
    Template nasDevicePart;

    @Inject
    @Location("vserver-nas-added")
    Template nasAddedPage;

    @Inject
    @Location("vserver-nas-delete")
    Template nasDeletePage;

    @Inject
    Operators operators;

    @Inject
    Realms realms;

    /**
     * The settings that going back to default's removes, in words: a pool's keys as "IP pool vpn", the others as the
     * forms call them, each once.
     */
    static List<String> removedInWords(java.util.Collection<String> keys) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String k : keys) {
            java.util.regex.Matcher pool = java.util.regex.Pattern.compile("auth\\.pool\\.([^.]+)\\..*").matcher(k);
            if (pool.matches() && !k.startsWith("auth.pool.sql.") && !k.equals("auth.pool.sessions")) {
                out.add("its IP pool " + pool.group(1));
            } else if (!k.equals("auth.pools")) {
                out.add(VirtualServerForm.words(k));
            }
        }
        return List.copyOf(out);
    }

    @Inject
    SecurityIdentity identity;

    @Context
    HttpServerRequest request;

    @Inject
    @Location("vservers")
    Template list;

    @Inject
    @Location("vservers-table")
    Template table;

    @Inject
    @Location("vserver")
    Template detail;

    @Inject
    @Location("vserver-form")
    Template formPage;

    @Inject
    @Location("vserver-created")
    Template created;

    @Inject
    @Location("vserver-delete")
    Template deletePage;

    @Inject
    @Location("vserver-auth-form")
    Template authFormPage;

    @Inject
    @Location("vserver-limits-form")
    Template limitsFormPage;

    @Inject
    @Location("vserver-preview")
    Template previewPart;

    @Inject
    @Location("vserver-auth-changes")
    Template authChangesPart;

    @Inject
    @Location("vserver-nas-changes")
    Template nasChangesPart;

    @Inject
    @Location("vserver-close-port")
    Template closePortPage;

    @Inject
    io.radiusward.console.audit.AuditLog auditLog;

    /** The newest entry about the virtual server or one of its NAS clients: "Last changed … by …". */
    io.radiusward.console.audit.AuditLog.Stored lastChange(String name) {
        java.util.Set<io.radiusward.console.audit.AuditEntry.Kind> kinds = java.util.EnumSet.complementOf(
                java.util.EnumSet.of(io.radiusward.console.audit.AuditEntry.Kind.SIGN_IN));
        List<io.radiusward.console.audit.AuditLog.Stored> found = auditLog.search(new io.radiusward.console.audit.AuditLog
                .Query(kinds, null, null, null, null, null, null, null, null, 1, name)); // its NAS clients' too
        return found.isEmpty() ? null : found.getFirst();
    }

    /** The header's words for it: "today 10:01 by admin". */
    String lastChangeText(io.radiusward.console.audit.AuditLog.Stored s) {
        return s == null ? null : Times.clockOrDay(s.entry().at()) + " by " + (s.entry().actor() == null ? "—"
                : s.entry().actor());
    }

    @Inject
    @Location("vserver-store-check")
    Template storeCheckPart;

    @Inject
    @Location("vserver-login-test")
    Template loginTestPage;

    @Inject
    @Location("vserver-secret")
    Template secretPage;

    /** Per virtual server, how many transports it listens on that no NAS client may use yet; one request for all. */
    private Map<String, Integer> unused(VirtualServers.Reading reading) {
        Map<String, Integer> out = new java.util.HashMap<>();
        if (!reading.ok()) {
            return out;
        }
        NasClients.Listing all = nasClients.of(null);
        if (!all.ok()) {
            return out;
        }
        for (VirtualServers.VirtualServer v : reading.servers()) {
            NasClients.Listing own = new NasClients.Listing(
                    all.entries().stream().filter(e -> e.virtualServer().equals(v.name())).toList(), null);
            int idle = Reach.idle(v, own).size();
            if (idle > 0) {
                out.put(v.name(), idle);
            }
        }
        return out;
    }

    @GET
    public TemplateInstance list(@QueryParam("deleted") String deleted, @QueryParam("q") String q,
            @QueryParam("show") String show) {
        return listed(list, q, show).data("admin", admin())
                .data("deleted", deleted != null && NAME.matcher(deleted).matches() ? deleted : null);
    }

    /** The table alone, refreshed by the page every 10 seconds. */
    @GET
    @Path("table")
    public TemplateInstance table(@QueryParam("q") String q, @QueryParam("show") String show) {
        return listed(table, q, show);
    }

    /** The list's chips: which servers each keeps. */
    static final List<String> SHOWS = List.of("warnings", "sessions", "file", "own");

    /** The list's data: the servers matching {@code q} (a name or a port), each with how it is doing. */
    private TemplateInstance listed(Template t, String q, String show) {
        VirtualServers.Reading reading = servers.all();
        String search = q == null ? "" : q.strip();
        String chip = show != null && SHOWS.contains(show) ? show : "";
        Map<String, VirtualServerAccounting.Health> health = accounting.health();
        Map<String, Integer> unused = unused(reading);
        java.util.function.Predicate<VirtualServers.VirtualServer> kept = v -> switch (chip) {
            case "warnings" -> warns(v, unused);
            case "sessions" -> health.containsKey(v.name()) && health.get(v.name()).online() > 0;
            case "file" -> v.fromFile();
            case "own" -> v.ownAuthentication();
            default -> true;
        };
        List<VirtualServers.VirtualServer> shown = !reading.ok() ? List.of()
                : reading.servers().stream().filter(v -> matches(v, search)).filter(kept).toList();
        Map<String, Long> counts = new LinkedHashMap<>(); // each chip's count, over the search
        for (String c : SHOWS) {
            counts.put(c, !reading.ok() ? 0 : reading.servers().stream().filter(v -> matches(v, search)).filter(v ->
                    switch (c) {
                        case "warnings" -> warns(v, unused);
                        case "sessions" -> health.containsKey(v.name()) && health.get(v.name()).online() > 0;
                        case "file" -> v.fromFile();
                        default -> v.ownAuthentication();
                    }).count());
        }
        Map<String, String> changed = new java.util.HashMap<>(); // "Last changed" per row, from the audit log
        for (VirtualServers.VirtualServer v : shown) {
            io.radiusward.console.audit.AuditLog.Stored s = lastChange(v.name());
            if (s != null) {
                changed.put(v.name(), lastChangeText(s));
            }
        }
        // "on 127.0.0.1" once in the foot when every one listens on the same address, else on each row
        java.util.Set<String> hosts = !reading.ok() ? java.util.Set.of() : reading.servers().stream()
                .map(VirtualServers.VirtualServer::listensOn).collect(java.util.stream.Collectors.toSet());
        return t.data("reading", reading)
                .data("shown", shown)
                .data("q", search)
                .data("qParam", (search.isEmpty() && chip.isEmpty()) ? "" : "?" + (search.isEmpty() ? "" : "q="
                        + java.net.URLEncoder.encode(search, java.nio.charset.StandardCharsets.UTF_8))
                        + (chip.isEmpty() ? "" : (search.isEmpty() ? "" : "&") + "show=" + chip))
                .data("show", chip)
                .data("showCounts", counts)
                .data("qOnly", search.isEmpty() ? "" : "q=" + java.net.URLEncoder.encode(search,
                        java.nio.charset.StandardCharsets.UTF_8) + "&")
                .data("changed", changed)
                .data("oneHost", hosts.size() == 1 ? hosts.iterator().next() : null)
                .data("health", health)
                .data("unused", unused)
                .data("serverUrl", servers.serverUrl());
    }

    /** What the list marks: not listening, an old port open, a transport no device uses, packets from strangers. */
    static boolean warns(VirtualServers.VirtualServer v, Map<String, Integer> unused) {
        return !v.allListening() || !v.draining().isEmpty() || unused.getOrDefault(v.name(), 0) > 0
                || v.unknownNas() > 0;
    }

    /** A virtual server matches a search by a part of its name, or by one of its ports. */
    static boolean matches(VirtualServers.VirtualServer v, String q) {
        if (q.isEmpty()) {
            return true;
        }
        String l = q.toLowerCase(java.util.Locale.ROOT);
        return v.name().toLowerCase(java.util.Locale.ROOT).contains(l)
                || v.ports().stream().anyMatch(p -> Integer.toString(p.port()).equals(l));
    }

    @GET
    @Path("{name}")
    public TemplateInstance general(@PathParam("name") String name, @QueryParam("done") String done) {
        return tab(name, "general", null).data("done", done == null ? null : DONE.get(done));
    }

    @GET
    @Path("{name}/nas")
    public TemplateInstance nasTab(
            @PathParam("name") String name, @QueryParam("done") String done, @QueryParam("deleted") String deleted,
            @QueryParam("unchanged") String unchanged,
            @QueryParam("q") String q, @QueryParam("activity") String activity, @QueryParam("apq") String apq,
            @QueryParam("aps") String aps, @QueryParam("ap") String ap, @QueryParam("apProblem") String apProblem) {
        TemplateInstance page = tab(name, "nas", null);
        NasClients.Listing nas = nasClients.of(name);
        // the access points behind each entry that tells them apart by MAC (ADR 0077): its catch-all, mostly
        String apState = aps == null || !java.util.Set.of("registered", "new", "blocked", "silent").contains(aps) ? ""
                : aps;
        String apSearch = apq == null ? "" : apq.strip();
        List<AccessPoints.Listing> apLists = nas == null || !nas.ok() ? List.of()
                : byMac(nas).stream().map(e -> accessPoints.of(e.name(), apSearch, apState)).toList();
        page.data("apLists", apLists)
                .data("apState", apState)
                .data("apSearch", apSearch)
                .data("apQuery", apSearch.isEmpty() ? "" : "&apq=" + java.net.URLEncoder.encode(apSearch,
                        java.nio.charset.StandardCharsets.UTF_8))
                .data("apDone", ap == null ? null : AP_DONE.get(ap))
                .data("apProblem", apProblem)
                .data("apNameMax", AccessPoints.NAME_MAX);
        if (nas != null && nas.ok()) { // its entries searched by name or address, and by activity
            NasResource.Filter filter = new NasResource.Filter(q, "", "", "", "", activity);
            page.data("shown", nas.entries().stream().filter(filter::keeps).toList())
                    .data("filter", filter)
                    .data("filterQuery", filter.q().isEmpty() ? "" : "&q=" + java.net.URLEncoder.encode(filter.q(),
                            java.nio.charset.StandardCharsets.UTF_8))
                    .data("allQuery", filter.q().isEmpty() ? "" : "?q=" + java.net.URLEncoder.encode(filter.q(),
                            java.nio.charset.StandardCharsets.UTF_8));
        }
        if (done != null && NasClientForm.NAME.matcher(done).matches()) {
            page.data("done", "Saved " + done + ". The servers apply it within seconds, without a restart.");
        } else if (deleted != null && NasClientForm.NAME.matcher(deleted).matches()) {
            page.data("done", deleted + " is deleted: the servers stop answering it within seconds.");
        } else if (unchanged != null && NasClientForm.NAME.matcher(unchanged).matches()) {
            page.data("done", "Nothing to save: " + unchanged + " is as it was.");
        }
        return page;
    }

    @GET
    @Path("{name}/authz/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance limitsForm(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = limitsEditable(name);
        return limitsPage(v, LimitsForm.of(v.settings(), java.util.Set.copyOf(v.secretNames())), List.of(), null, false);
    }

    @POST
    @Path("{name}/authz/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object limitsSave(@PathParam("name") String name, jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = limitsEditable(name);
        LimitsForm form = LimitsForm.from(f, v.secretNames().contains(LimitsForm.SQL_PASSWORD));
        long version = Long.parseLong(f.getFirst("version") == null ? "-1" : f.getFirst("version"));
        if ("add".equals(f.getFirst("action"))) { // one more counter row, nothing saved
            return limitsPage(v, form.withRow(), List.of(), null, false);
        }
        List<VirtualServerForm.Problem> problems = form.check();
        if (!problems.isEmpty()) {
            return limitsPage(v, form, problems, null, false);
        }
        if (v.version() != version) {
            return limitsPage(v, form, List.of(), conflict(name), false);
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) { // limits and rules decide who gets in: your password again
            String password = f.getFirst("confirmPassword");
            if (password == null || password.isEmpty()) {
                return limitsPage(v, form, List.of(), null, true);
            }
            if (!operators.confirm(actor, password, f.getFirst("code"), "change the usage counters and rules of virtual server " + name)) {
                return limitsPage(v, form,
                        List.of(new VirtualServerForm.Problem("confirmPassword", "That password or code is not right.")),
                        null, true);
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        VirtualServerWrites.Outcome o = writes.replaceLimits(actor, name, version, v.settings(), form);
        if (!o.ok()) {
            return limitsPage(v, form, o.problems(), o.conflict() ? conflict(name) : o.message(), false);
        }
        if (!o.written().applied()) {
            return authzTab(name, null, null).data("problem", "Stored, but the RADIUS servers did not apply it, so "
                    + name + " still runs what it had: " + o.written().refused() + ". Edit it again to correct this.");
        }
        return Response.seeOther(URI.create("/vservers/" + name + "/authz?done=limits")).build();
    }

    /** Only a stored virtual server with authentication of its own has counters and rules to change here. */
    private VirtualServers.VirtualServer limitsEditable(String name) {
        VirtualServers.VirtualServer v = editable(name);
        if (!v.ownAuthentication()) {
            throw new jakarta.ws.rs.WebApplicationException(Response.seeOther(
                    URI.create("/vservers/" + name + "/authz")).build());
        }
        return v;
    }

    private TemplateInstance limitsPage(VirtualServers.VirtualServer v, LimitsForm form,
            List<VirtualServerForm.Problem> problems, String message, boolean confirm) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        List<String> summary = new java.util.ArrayList<>();
        byField.forEach((field, why) -> summary.add(field.replaceFirst("^counter(\\d+)\\.(.*)$", "counter $1, $2") + ": "
                + why));
        List<Map<String, String>> rowProblems = new java.util.ArrayList<>(); // each counter row's, by its field
        for (int i = 0; i < form.rows().size(); i++) {
            Map<String, String> mine = new LinkedHashMap<>();
            String prefix = "counter" + i + ".";
            byField.forEach((field, why) -> {
                if (field.startsWith(prefix)) {
                    mine.put(field.substring(prefix.length()), why);
                }
            });
            rowProblems.add(mine);
        }
        return limitsFormPage.data("name", v.name())
                .data("rowProblems", rowProblems)
                .data("v", v)
                .data("f", form)
                .data("problems", byField)
                .data("summary", summary)
                .data("problem", general.isEmpty() ? null : general.toString())
                .data("confirm", confirm)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    @GET
    @Path("{name}/authz")
    public TemplateInstance authorization(@PathParam("name") String name, @QueryParam("user") String user,
            @QueryParam("done") String done) {
        return authzTab(name, user, done);
    }

    private TemplateInstance authzTab(String name, String user, String done) {
        TemplateInstance page = tab(name, "authz", done);
        String u = user == null ? "" : user.strip();
        return page.data("lookUser", u).data("userGiven", u.isEmpty() ? null : accounting.lastGiven(name, u))
                .data("userDays", VirtualServerAccounting.USER_DAYS);
    }

    @GET
    @Path("{name}/{tab:auth|acct}")
    public TemplateInstance tab(@PathParam("name") String name, @PathParam("tab") String tab,
            @QueryParam("done") String done) {
        checked(name);
        VirtualServers.Reading reading = servers.one(name);
        VirtualServers.VirtualServer v = reading.ok() ? reading.servers().getFirst() : null;
        NasClients.Listing nas = v != null ? nasClients.of(name) : null; // every tab: what listens unused
        // its own authentication is compared with default's, side by side
        VirtualServers.Auth defaultAuth = null;
        List<String> defaultRealms = List.of();
        if (tab.equals("auth") && v != null && v.ownAuthentication()) {
            VirtualServers.Reading d = servers.one("default");
            defaultAuth = d.ok() ? d.servers().getFirst().auth() : null;
            defaultRealms = d.ok() ? d.servers().getFirst().realms() : List.of();
        }
        List<Certificates.Presented> presented = List.of(); // what it presents: on the tabs that show it
        Certificates.Presented defaultEap = null; // default's EAP certificate, for the comparison
        if (v != null) {
            VirtualServers.Reading every = servers.all();
            Certificates.Page certs = certificates.page(every.ok() ? every.servers() : List.of());
            presented = certs.ok() ? Certificates.presentedBy(certs, v) : List.of();
            if (certs.ok() && every.ok() && defaultAuth != null) {
                defaultEap = every.servers().stream().filter(VirtualServers.VirtualServer::isDefault).findFirst()
                        .map(d -> Certificates.presentedBy(certs, d)).orElse(List.of()).stream()
                        .filter(c -> c.transports().equals("EAP")).findFirst().orElse(null);
            }
        }
        List<String> usingDefault = List.of(); // on default's own tab: who uses its settings
        if (tab.equals("auth") && v != null && v.isDefault()) {
            VirtualServers.Reading every = servers.all();
            usingDefault = every.ok() ? every.servers().stream()
                    .filter(x -> !x.isDefault() && !x.ownAuthentication()).map(VirtualServers.VirtualServer::name)
                    .toList() : List.of();
        }
        List<NasClients.Unknown> unknowns = List.of(); // on its NAS tab: the senders it dropped
        if (tab.equals("nas") && v != null) {
            unknowns = nasClients.unknown().senders().stream().filter(u -> name.equals(u.virtualServer())).toList();
        }
        String identity = v == null ? null : v.settings().get("catch-all.identity");
        Map<String, String> poolInfo = new java.util.HashMap<>(); // its pools' addresses and use, beside their names
        if (tab.equals("authz") && v != null && v.auth() != null && !v.auth().pools().isEmpty()) {
            for (Realms.PoolRow p : realms.page().pools()) {
                if (v.auth().pools().contains(p.name())) {
                    poolInfo.put(p.name(), p.addresses() + (p.inUse() == null ? "" : " · "
                            + io.radiusward.console.Numbers.grouped(p.inUse()) + " of "
                            + io.radiusward.console.Numbers.grouped(p.size()) + " in use"));
                }
            }
        }
        Map<String, String> realmTrouble = new java.util.HashMap<>(); // a realm it forwards that forwards nothing now
        if (tab.equals("auth") && v != null && !v.realms().isEmpty()) {
            for (Realms.RealmRow r : realms.page().realms()) {
                if (v.realms().contains(r.name()) && r.virtualServers().contains(v.name())
                        && r.state().tone().equals("bad")) {
                    realmTrouble.put(r.name(), r.state().text());
                }
            }
        }
        VirtualServerAccounting.Facts acct = null; // its Accounting tab: records, sessions, logins
        long nasCount = 0;
        long maRequired = 0;
        boolean byMac = identity != null && identity.contains("called-station-id");
        List<String> ownIdle = new java.util.ArrayList<>(); // NAS clients with an idle timeout of their own
        if (v != null) {
            acct = accounting.read(v.name(), Times.zone());
        }
        if (tab.equals("acct") && v != null) {
            for (NasClients.Entry e : nasClients.of(v.name()).entries()) {
                String t = e.settings().get("idle.timeout");
                if (t != null && !t.isBlank()) {
                    ownIdle.add(e.name() + " " + t);
                }
                nasCount++;
                if ("required".equals(e.settings().get("message-authenticator"))) {
                    maRequired++;
                }
                String id = e.settings().get("identity");
                byMac |= id != null && id.contains("called-station-id");
            }
        }
        return detail.data("presented", presented)
                .data("lastChange", v == null ? null : lastChangeText(lastChange(name)))
                .data("acct", acct)
                .data("acctLive", acct != null && !acct.off() && acct.problem() == null)
                // nothing at all: one line, not three noughts
                .data("quiet", acct != null && acct.active() == 0 && acct.endedToday() == 0
                        && (acct.logins() == null || acct.logins().logins() == 0))
                .data("given", tab.equals("authz") && v != null ? accounting.given(v.name()) : List.of())
                .data("givenDays", VirtualServerAccounting.GIVEN_DAYS)
                .data("lookUser", "")
                .data("userGiven", null)
                .data("userDays", VirtualServerAccounting.USER_DAYS)
                .data("ownIdle", ownIdle)
                .data("certDays", Certificates.fewestDays(presented))
                .data("certWhich", Certificates.firstToExpire(presented))
                .data("mainPorts", v == null ? "" : mainPorts(v))
                .data("moreTransports", v == null ? 0 : moreTransports(v))
                .data("sinks", tab.equals("acct") && v != null ? sinkHealth.read() : null)
                .data("acctNas", nasCount)
                .data("acctMaRequired", maRequired)
                .data("acctByMac", byMac)
                .data("poolInfo", poolInfo)
                .data("realmTrouble", realmTrouble)
                .data("apLists", List.of()) // the NAS tab's access points fill these
                .data("apState", "")
                .data("apSearch", "")
                .data("apQuery", "")
                .data("apDone", null)
                .data("apProblem", null)
                .data("apNameMax", AccessPoints.NAME_MAX)
                .data("shown", null) // the NAS tab's search fills these
                .data("filter", null)
                .data("filterQuery", "")
                .data("allQuery", "")
                .data("unknowns", unknowns)
                .data("catchAllByMac", identity != null && identity.contains("called-station-id")) // else by address
                .data("defaultEap", defaultEap)
                .data("usingDefault", usingDefault)
                .data("defaultRealms", defaultRealms)
                .data("eapPresented", presented.stream().filter(c -> c.transports().equals("EAP")).findFirst()
                        .orElse(null))
                .data("name", name)
                .data("defaultAuth", defaultAuth)
                .data("reading", reading)
                .data("v", v)
                .data("tab", tab)
                .data("tabs", TABS)
                .data("admin", admin())
                .data("done", done == null ? null : DONE.get(done))
                .data("problem", null)
                .data("firewall", v == null ? "" : Reach.firewall(v, nas))
                .data("testCommands", v == null ? "" : Reach.tests(v, null))
                .data("transports", v == null ? List.of() : Reach.transports(v, nas))
                .data("idle", v == null ? List.of() : Reach.idle(v, nas))
                .data("nasListing", nas)
                .data("serverUrl", servers.serverUrl());
    }

    /** The ports deleting it closes: the servers' list, with an old port still open after a move added. */
    static List<String> withDraining(List<String> ports, VirtualServers.VirtualServer v) {
        List<String> out = new java.util.ArrayList<>(ports);
        for (VirtualServers.Port p : v.draining()) {
            String named = p.port() + "/" + (p.tcp() ? "tcp" : "udp");
            if (!out.contains(named)) {
                out.add(named + " (old port, still open)");
            }
        }
        return out;
    }

    /** Ports as the servers name them ({@code UDP 21883}), in the order of their numbers. */
    static List<String> inPortOrder(List<String> ports) {
        return ports.stream().sorted(java.util.Comparator.comparingInt(VirtualServersResource::portNumber)
                .thenComparing(java.util.Comparator.naturalOrder())).toList();
    }

    private static int portNumber(String p) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(p);
        int last = Integer.MAX_VALUE;
        while (m.find()) {
            last = Integer.parseInt(m.group(1));
        }
        return last;
    }

    /** The header's ports: UDP authentication / accounting, else the first one it listens on. */
    static String mainPorts(VirtualServers.VirtualServer v) {
        if (v.accountingPort() >= 0) {
            return "UDP " + (v.authPort() >= 0 ? v.authPort() : "—") + " / " + v.accountingPort();
        }
        if (v.current().isEmpty()) {
            return "";
        }
        VirtualServers.Port p = v.current().getFirst(); // say what it is: "RadSec 21844", not "TCP 21844"
        String what = switch (p.kind()) {
            case "radsec" -> "RadSec";
            case "dtls" -> "DTLS";
            case "tcp-auth", "tcp-accounting" -> "RADIUS/TCP";
            case "tacacs-tls" -> "TACACS+ over TLS";
            case "tacacs-plain" -> "TACACS+";
            default -> p.tcp() ? "TCP" : "UDP";
        };
        return what + " " + p.port();
    }

    /** How many of its listening ports the header leaves to the General tab. */
    static int moreTransports(VirtualServers.VirtualServer v) {
        long udp = v.current().stream().filter(p -> p.kind().equals("auth") || p.kind().equals("accounting")).count();
        return (int) (v.current().size() - (v.accountingPort() >= 0 ? udp : Math.min(1, v.current().size())));
    }

    // ---- New (VS2) ------------------------------------------------------------------------------------------------

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newForm() {
        VirtualServers.Reading all = servers.all();
        VirtualServerForm fresh = VirtualServerForm.fresh(takenPorts(all));
        if (!all.transports().auth()) { // the servers do no authentication: an authentication port would be refused
            fresh = fresh.withoutAuthPort();
        }
        return form(fresh, true, -1, Map.of(), List.of(), null, false);
    }

    @POST
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object create(@BeanParam Fields f) {
        VirtualServerForm form = f.form(null);
        VirtualServers.Reading all = servers.all();
        List<VirtualServerForm.Problem> problems = form.check(true, portsOf(all, null), all.transports());
        if (!problems.isEmpty()) {
            return form(form, true, -1, Map.of(), problems, null, false);
        }
        VirtualServerWrites.Outcome o = writes.create(actor(), form);
        if (!o.ok()) {
            return form(form, true, -1, Map.of(), o.problems(), o.message(), false);
        }
        if (o.written().secret() != null) {
            shownOnce.keep(session(), form.name(), Map.of("secret", o.written().secret()), Instant.now());
        }
        return Response.seeOther(URI.create("/vservers/" + form.name() + "/created")).build();
    }

    /** After New (or a catch-all added): its secret this once, the ports and what to do outside radiusward. */
    @GET
    @Path("{name}/created")
    @RolesAllowed(Roles.ADMIN)
    public Response created(@PathParam("name") String name) {
        checked(name);
        String secret = shownOnce.take(session(), name, Instant.now()).get("secret");
        VirtualServers.Reading reading = servers.one(name);
        VirtualServers.VirtualServer v = reading.ok() ? reading.servers().getFirst() : null;
        NasClients.Listing nas = v != null ? nasClients.of(name) : null;
        TemplateInstance page = created.data("name", name)
                .data("secret", secret)
                .data("reading", reading)
                .data("v", v)
                .data("firewall", v == null ? "" : Reach.firewall(v, nas))
                .data("testCommands", v == null ? "" : Reach.tests(v, secret))
                .data("idle", v == null ? List.of() : Reach.idle(v, nas));
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    // ---- What you will get: New and Edit's panel, as the General tab would show it after saving ----------------------

    @POST
    @Path("new/preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance newPreview(@BeanParam Fields f) {
        VirtualServers.Reading all = servers.all();
        VirtualServerForm form = f.form(null);
        return preview(form, null, null, form.check(true, portsOf(all, null), all.transports()), defaultHost(all));
    }

    @POST
    @Path("{name}/edit/preview")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance editPreview(@PathParam("name") String name, @BeanParam Fields f) {
        VirtualServers.VirtualServer v = editable(name);
        VirtualServers.Reading all = servers.all();
        VirtualServerForm form = f.form(name);
        return preview(form, v, nasClients.of(name), form.check(false, portsOf(all, name), all.transports()),
                defaultHost(all));
    }

    /** The panel: its ports, the firewall rule, what is missing, and its NAS clients, from the same code as General. */
    private TemplateInstance preview(VirtualServerForm form, VirtualServers.VirtualServer before,
            NasClients.Listing nas, List<VirtualServerForm.Problem> problems, String defaultHost) {
        return previewData(previewPart.instance(), form, before == null ? null : before.settings(), nas, problems,
                defaultHost);
    }

    /** The panel's data on {@code t}, each key {@code pv…}: the form page has keys of its own by the same names. */
    private TemplateInstance previewData(TemplateInstance t, VirtualServerForm form, Map<String, String> before,
            NasClients.Listing nas, List<VirtualServerForm.Problem> problems, String defaultHost) {
        VirtualServers.VirtualServer v = previewed(form, before);
        List<String> missing = new java.util.ArrayList<>();
        boolean tls = v.port("radsec").isPresent() || v.port("dtls").isPresent();
        if (tls && form.radsecCertificate().isBlank()) {
            missing.add("RadSec and DTLS: no certificate of its own, so the servers' own (radsec.certificate)");
        }
        if (v.port("tacacs-tls").isPresent() && form.tacacsCertificate().isBlank()) {
            missing.add("TACACS+ over TLS: no certificate of its own, so the servers' own (tacacs.tls.certificate)");
        }
        String host = form.host().isEmpty() ? defaultHost : form.host();
        if (host != null && loopback(host) != null) {
            missing.add(host + " is a loopback address: no NAS reaches it");
        }
        // the one line the save bar shows on a narrow screen: "3 ports · 2 firewall rules · 1 note · Name: …"
        long portCount = v.current().size();
        long rules = Reach.firewall(v, nas).lines().filter(l -> !l.isBlank()).count();
        String strip = portCount + (portCount == 1 ? " port" : " ports") + " · " + rules
                + (rules == 1 ? " firewall rule" : " firewall rules")
                + (missing.isEmpty() ? "" : " · " + missing.size() + (missing.size() == 1 ? " note" : " notes"))
                + " · " + (problems.isEmpty() ? "ready to save" : "not ready: " + (problems.getFirst().field().isEmpty()
                        ? problems.getFirst().message() : VirtualServerForm.label(problems.getFirst().field()).toLowerCase(
                                java.util.Locale.ROOT) + " " + problems.getFirst().message()));
        return t.data("pvStrip", strip)
                .data("pvTransports", Reach.transports(v, nas))
                .data("pvFirewall", Reach.firewall(v, nas))
                .data("pvHost", host == null || host.isEmpty() ? "default's address" : host)
                .data("pvMissing", missing)
                .data("pvProblems", problems.stream().map(p -> (p.field().isEmpty() ? "" : VirtualServerForm.label(
                        p.field()) + ": ") + p.message()).toList())
                .data("pvCatchAll", form.catchAll() ? form.catchAllAddress() : null)
                .data("pvNasCount", nas == null || !nas.ok() ? 0 : nas.entries().size())
                .data("pvCreating", before == null);
    }

    /** The virtual server as it would be with this form saved: its ports listening, its settings the form's. */
    static VirtualServers.VirtualServer previewed(VirtualServerForm form, Map<String, String> before) {
        Map<String, String> settings = form.settings(before == null ? Map.of() : before);
        List<VirtualServers.Port> ports = new java.util.ArrayList<>();
        String[][] kinds = {
            {"auth.port", "auth", "udp"}, {"accounting.port", "accounting", "udp"}, {"radsec.port", "radsec", "tls"},
            {"dtls.port", "dtls", "dtls"}, {"tcp.auth.port", "auth", "tcp"}, {"tcp.accounting.port", "accounting", "tcp"},
            {"tacacs.tls.port", "tacacs", "tls"}, {"tacacs.plain.port", "tacacs", "plain"}};
        for (String[] k : kinds) {
            String value = settings.getOrDefault(k[0], "");
            if (value.matches("\\d{1,5}")) {
                ports.add(new VirtualServers.Port(k[1], k[2], Integer.parseInt(value), "listening", 0, Double.NaN, "", 0,
                        List.of()));
            }
        }
        String name = form.name().isEmpty() ? "new" : form.name();
        return new VirtualServers.VirtualServer(name, "database", settings.getOrDefault("listen.host", ""),
                ports, 0, List.of(), false, List.of(), "none", List.of(), 0, settings, form.catchAll() ? name + "-catch-all" : null, null,
                List.of(), true, "", List.of(), 0, 0, null, List.of());
    }

    // ---- Edit (VS2) -----------------------------------------------------------------------------------------------

    @GET
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance editForm(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = editable(name);
        return form(VirtualServerForm.of(name, v.settings()), false, v.version(), v.settings(), List.of(), null, false)
                .data("v", v);
    }

    @POST
    @Path("{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object edit(
            @PathParam("name") String name,
            @BeanParam Fields f,
            @FormParam("version") long version,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = editable(name);
        VirtualServerForm form = f.form(name);
        VirtualServers.Reading all = servers.all();
        List<VirtualServerForm.Problem> problems = form.check(false, portsOf(all, name), all.transports());
        if (!problems.isEmpty()) {
            return form(form, false, version, v.settings(), problems, null, false).data("v", v);
        }
        if (v.version() != version) {
            return form(form, false, version, v.settings(), List.of(), conflict(name), false).data("v", v);
        }
        Operators.Actor actor = actor();
        if (form.settings(v.settings()).equals(v.settings())) { // nothing to send, nothing to record
            return Response.seeOther(URI.create("/vservers/" + name + "?done=unchanged")).build();
        }
        if (form.weakens(v.settings()) && !actor.stepUpFresh(Instant.now())) {
            if (password == null || password.isEmpty()) {
                return form(form, false, version, v.settings(), List.of(), null, true).data("v", v);
            }
            if (!operators.confirm(actor, password, code, "let more devices reach virtual server " + name)) {
                return form(form, false, version, v.settings(),
                                List.of(new VirtualServerForm.Problem("password", "That password or code is not right.")),
                                null, true)
                        .data("v", v);
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        VirtualServerWrites.Outcome o = writes.replace(actor, name, version, v.settings(), form);
        if (!o.ok()) {
            return form(form, false, version, v.settings(), o.problems(), o.conflict() ? conflict(name) : o.message(),
                            false)
                    .data("v", v);
        }
        if (o.written().secret() != null) { // a catch-all added: its secret once
            shownOnce.keep(session(), name, Map.of("secret", o.written().secret()), Instant.now());
            return Response.seeOther(URI.create("/vservers/" + name + "/created")).build();
        }
        return Response.seeOther(URI.create("/vservers/" + name + "?done=saved")).build();
    }

    // ---- Authentication (VS5b) ------------------------------------------------------------------------------------

    /** What saving "Who may log in" would change, as the form stands: refreshed while it is filled in. */
    @POST
    @Path("{name}/auth/changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance authChanges(@PathParam("name") String name,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = editable(name);
        return authChangesPart.data("changes", changes(v, authFormOf(f)));
    }

    private List<AuthChanges.Change> changes(VirtualServers.VirtualServer v, AuthForm form) {
        Map<String, String> use = new java.util.HashMap<>(); // its pools' use, in the words the Delete page has
        List<String> pools = LimitsForm.names(v.settings().get("auth.pools"));
        if (!pools.isEmpty()) {
            for (Realms.PoolRow p : realms.page().pools()) {
                if (pools.contains(p.name()) && p.inUse() != null) {
                    use.put(p.name(), io.radiusward.console.Numbers.grouped(p.inUse()) + " of "
                            + io.radiusward.console.Numbers.grouped(p.size()) + " in use");
                }
            }
        }
        List<AuthChanges.Change> out = new java.util.ArrayList<>(
                AuthChanges.of(v.settings(), java.util.Set.copyOf(v.secretNames()), form, use));
        // another CA behind the EAP certificate: devices ask their users or refuse, as Renew warns
        String was = v.settings().getOrDefault("auth.eap.tls.certificate", "");
        String now = form.eapCertificate() == null ? "" : form.eapCertificate().strip();
        if (form.own() && !was.isEmpty() && !now.isEmpty() && !was.equals(now)) {
            VirtualServers.Reading every = servers.all();
            Certificates.Page certs = certificates.page(every.ok() ? every.servers() : List.of());
            String from = issuerOf(certs, was);
            String to = issuerOf(certs, now);
            if (from != null && to != null && !from.equals(to)) {
                out.add(new AuthChanges.Change("warning", "the EAP certificate is from another CA, " + from + " → "
                        + to + ": phones and laptops ask their users whether to trust it, or refuse, until their"
                        + " profiles trust " + to));
            }
        }
        return out;
    }

    /** The CA that signed certificate {@code setting} (a file's path, or {@code db:<name>}); null when not known. */
    private static String issuerOf(Certificates.Page certs, String setting) {
        if (!certs.ok()) {
            return null;
        }
        return certs.certificates().stream().filter(r -> r.key().equals(setting) && r.leaf() != null).findFirst()
                .map(r -> r.leaf().issuerCn()).orElse(null);
    }

    @GET
    @Path("{name}/auth/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance authForm(@PathParam("name") String name, @QueryParam("own") String own) {
        VirtualServers.VirtualServer v = editable(name);
        AuthForm form = AuthForm.of(v.settings(), java.util.Set.copyOf(v.secretNames()));
        boolean fresh = "true".equals(own) && !form.own();
        if (fresh) { // "use settings of its own": from default's, as the servers report them
            VirtualServers.Reading d = servers.one("default");
            form = form.startingOwn(d.ok() ? d.servers().getFirst().auth() : null);
        }
        return authPage(v, form, List.of(), null, false).data("fresh", fresh);
    }

    @POST
    @Path("{name}/auth/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object authSave(@PathParam("name") String name, jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = editable(name);
        AuthForm form = authFormOf(f).withDefaults(certificates.page());
        long version = Long.parseLong(f.getFirst("version") == null ? "-1" : f.getFirst("version"));
        if ("add".equals(f.getFirst("action"))) { // one more store row, nothing saved
            List<AuthForm.Store> more = new java.util.ArrayList<>(form.stores());
            more.add(new AuthForm.Store("", "file", "", "", "", "", "", "", "", false, false, false));
            return authPage(v, new AuthForm(form.own(), more, form.eapMethods(), form.eapCertificate(), form.eapKey(),
                    form.eapCa(), form.totpMode(), form.totpDigits(), form.rejectDelay(), form.eapRevocation()), List.of(),
                    null, false);
        }
        List<VirtualServerForm.Problem> problems = form.check();
        if (!problems.isEmpty()) {
            return authPage(v, form, problems, null, false);
        }
        if (v.version() != version) {
            return authPage(v, form, List.of(), conflict(name), false);
        }
        Operators.Actor actor = actor();
        if (form.settings(v.settings()).equals(v.settings())
                && form.secrets(java.util.Set.copyOf(v.secretNames())).isEmpty()) { // nothing to send or record
            return Response.seeOther(URI.create("/vservers/" + name + "/auth?done=unchanged")).build();
        }
        if (!actor.stepUpFresh(Instant.now())) { // who may log in: always your password again
            String password = f.getFirst("confirmPassword");
            if (password == null || password.isEmpty()) {
                return authPage(v, form, List.of(), null, true);
            }
            if (!operators.confirm(actor, password, f.getFirst("code"), "change who may log in on virtual server " + name)) {
                return authPage(v, form,
                        List.of(new VirtualServerForm.Problem("confirmPassword", "That password or code is not right.")),
                        null, true);
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        VirtualServerWrites.Outcome o = writes.replaceAuth(actor, name, version, v.settings(),
                java.util.Set.copyOf(v.secretNames()), form);
        if (!o.ok()) {
            List<VirtualServerForm.Problem> mapped = o.problems().stream()
                    .map(p -> new VirtualServerForm.Problem(authField(form, p.field()), p.message()))
                    .toList();
            return authPage(v, form, mapped, o.conflict() ? conflict(name) : o.message(), false);
        }
        if (!o.written().applied()) { // stored, not in use: say so where the admin lands, with the servers' reason
            return tab(name, "auth", null).data("problem", "Stored, but the RADIUS servers did not apply it, so "
                    + name + " still decides with what it had: " + o.written().refused()
                    + ". Edit it again to correct this.");
        }
        return Response.seeOther(URI.create("/vservers/" + name + "/auth?done=auth")).build();
    }

    // ---- Test a login (V5g) ---------------------------------------------------------------------------------------

    @GET
    @Path("{name}/login-test")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance loginTestForm(@PathParam("name") String name, @QueryParam("user") String user,
            @QueryParam("nas") String nas, @QueryParam("calling") String calling, @QueryParam("called") String called,
            @QueryParam("back") String back) {
        // filled in from a login of the Login log ("Test this login"): where it connected too, which rules may read
        return loginTestPage(existing(name), user == null ? "" : user, nas == null ? "" : nas,
                called == null ? "" : called, calling == null ? "" : calling, null).data("back", back(back));
    }

    /** Where "back" leads from the login test: the Login log as it was left, and nowhere else. */
    static String back(String back) {
        return back != null && back.matches("/logins(\\?[A-Za-z0-9_.~%&=:+\\-]*)?") ? back : null;
    }

    @POST
    @Path("{name}/login-test")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance loginTest(@PathParam("name") String name, @FormParam("user") String user,
            @FormParam("password") String password, @FormParam("nas") String nas,
            @FormParam("calledStationId") String called, @FormParam("callingStationId") String calling,
            @FormParam("back") String back) {
        VirtualServers.VirtualServer v = existing(name);
        String u = user == null ? "" : user.trim();
        if (u.isEmpty()) {
            return loginTestPage(v, u, nas, called, calling,
                    new VirtualServerWrites.LoginResult("", "", List.of(), "Enter a user name."))
                    .data("back", back(back));
        }
        Map<String, String> attributes = new LinkedHashMap<>();
        if (called != null && !called.isBlank()) {
            attributes.put("Called-Station-Id", called.trim());
        }
        if (calling != null && !calling.isBlank()) {
            attributes.put("Calling-Station-Id", calling.trim());
        }
        return loginTestPage(v, u, nas, called, calling, writes.testLogin(actor(), name, u, password, nas, attributes))
                .data("back", back(back));
    }

    private TemplateInstance loginTestPage(VirtualServers.VirtualServer v, String user, String nas, String called,
            String calling, VirtualServerWrites.LoginResult result) {
        NasClients.Listing listing = nasClients.of(v.name());
        List<String> entries = listing != null && listing.ok()
                ? listing.entries().stream().map(NasClients.Entry::name).toList()
                : List.of();
        return loginTestPage.data("name", v.name())
                .data("v", v)
                .data("user", user == null ? "" : user)
                .data("nas", nas == null ? "" : nas)
                .data("called", called == null ? "" : called)
                .data("calling", calling == null ? "" : calling)
                .data("entries", entries)
                .data("result", result);
    }

    /** "Check it" next to store {@code store} (its row): the servers try it with the form's values as typed. */
    @POST
    @Path("{name}/auth/store-check")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance storeCheck(@PathParam("name") String name, @QueryParam("store") int index,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        editable(name);
        AuthForm form = authFormOf(f).withDefaults(certificates.page());
        if (index < 0 || index >= form.stores().size() || form.stores().get(index).blank()) {
            return storeCheckPart.data("check", new VirtualServerWrites.StoreCheck(false, 0, "Fill in the store first."));
        }
        AuthForm.Store store = form.stores().get(index);
        List<VirtualServerForm.Problem> problems = form.check().stream()
                .filter(p -> p.field().startsWith("store" + index + ".") && !p.field().endsWith(".password"))
                .toList();
        if (!problems.isEmpty()) {
            return storeCheckPart.data("check",
                    new VirtualServerWrites.StoreCheck(false, 0, "Not checked: " + problems.getFirst().message()));
        }
        return storeCheckPart.data("check", writes.checkStore(name, store));
    }

    /** The form as posted: {@code store<i>.<field>} rows, EAP methods ticked, the rest by name. */
    static AuthForm authFormOf(jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        List<AuthForm.Store> stores = new java.util.ArrayList<>();
        for (int i = 0; i < 20 && f.containsKey("store" + i + ".type"); i++) {
            String p = "store" + i + ".";
            stores.add(new AuthForm.Store(f.getFirst(p + "name"), f.getFirst(p + "type"), f.getFirst(p + "path"),
                    f.getFirst(p + "url"), f.getFirst(p + "user"), f.getFirst(p + "password"),
                    f.getFirst(p + "bindDn"), f.getFirst(p + "baseDn"), f.getFirst(p + "userFilter"),
                    f.containsKey(p + "chap"), f.containsKey(p + "mschap"), "true".equals(f.getFirst(p + "hasPassword"))));
        }
        List<String> eap = AuthForm.EAP.stream().filter(m -> f.containsKey("eap." + m)).toList();
        // the pickers (ADR 0076): a stored certificate by db:<name>, none, or a file by its path; older forms send paths
        String certificate = f.getFirst("eapCertificate");
        String key = f.getFirst("eapKey");
        if (f.containsKey("eapSource")) {
            String source = String.valueOf(f.getFirst("eapSource"));
            certificate = source.equals("file") ? f.getFirst("eapCertificateFile") : source;
            key = source.equals("file") ? key : "";
        }
        String ca = f.getFirst("eapCa");
        if (f.containsKey("eapCaSource")) {
            String source = String.valueOf(f.getFirst("eapCaSource"));
            ca = source.equals("file") ? f.getFirst("eapCaFile") : source;
        }
        return new AuthForm("own".equals(f.getFirst("settings")), stores, eap, certificate, key, ca,
                String.valueOf(f.getFirst("totpMode")),
                String.valueOf(f.getFirst("totpDigits")), String.valueOf(f.getFirst("rejectDelay")),
                new AuthForm.Revocation(f.getFirst("eapRevocation"), f.getFirst("eapOcspUrl"), f.getFirst("eapCrl"),
                        f.containsKey("eapSoftFail")));
    }

    /** The form field a server's refusal names: a store's setting → that store's row, else the section. */
    static String authField(AuthForm form, String setting) {
        if (setting.startsWith("auth.store.")) {
            String rest = setting.substring("auth.store.".length());
            for (int i = 0; i < form.stores().size(); i++) {
                String prefix = form.stores().get(i).name() + ".";
                if (rest.startsWith(prefix)) {
                    String key = rest.substring(prefix.length());
                    return "store" + i + "." + switch (key) {
                        case "bind.dn" -> "bindDn";
                        case "base.dn" -> "baseDn";
                        case "user.filter" -> "userFilter";
                        case "bind.password" -> "password";
                        default -> key;
                    };
                }
            }
        }
        if (setting.startsWith("secrets.auth.store.")) {
            return authField(form, setting.substring("secrets.".length()));
        }
        return setting.startsWith("auth.eap.tls.ca") ? "eapCa"
                : setting.startsWith("auth.eap.tls") ? "eapCertificate"
                : setting.startsWith("auth.eap") ? "eap"
                : "";
    }

    private TemplateInstance authPage(VirtualServers.VirtualServer v, AuthForm form,
            List<VirtualServerForm.Problem> problems, String message, boolean confirm) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        List<String> summary = new java.util.ArrayList<>();
        byField.forEach((field, why) -> summary.add(authLabel(form, field) + ": " + why));
        java.util.Set<String> others = new java.util.TreeSet<>();
        for (String k : v.settings().keySet()) { // its own auth.* this form does not show: kept, and named
            if (k.startsWith("auth.") && !k.equals("auth.port") && !AuthForm.shows(k, form)) {
                others.add(k);
            }
        }
        List<Map<String, String>> storeProblems = new java.util.ArrayList<>();
        for (int i = 0; i < form.stores().size(); i++) {
            Map<String, String> mine = new LinkedHashMap<>();
            String prefix = "store" + i + ".";
            byField.forEach((field, why) -> {
                if (field.startsWith(prefix)) {
                    mine.put(field.substring(prefix.length()), why);
                }
            });
            storeProblems.add(mine);
        }
        return authFormPage.data("eapPickers", CertificatePickers.eap(form, certificates.page(), v.name()))
                .data("changes", changes(v, form))
                .data("name", v.name())
                .data("storeProblems", storeProblems)
                .data("v", v)
                .data("f", form)
                .data("eapOptions", AuthForm.EAP)
                .data("delays", AuthForm.REJECT_DELAYS)
                .data("problems", byField)
                .data("summary", summary)
                .data("problem", general.isEmpty() ? null : general.toString())
                .data("confirm", confirm)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                .data("others", removedInWords(others))
                .data("fresh", false);
    }

    private static String authLabel(AuthForm form, String field) {
        if (field.startsWith("store")) {
            int dot = field.indexOf('.');
            int i = Integer.parseInt(field.substring(5, dot));
            String name = i < form.stores().size() && !form.stores().get(i).name().isEmpty()
                    ? form.stores().get(i).name() : "store " + (i + 1);
            String what = switch (field.substring(dot + 1)) {
                case "path" -> "users file";
                case "url" -> "URL";
                case "user" -> "database user";
                case "baseDn" -> "base DN";
                case "bindDn" -> "service account";
                default -> field.substring(dot + 1);
            };
            return "Store " + name + ", " + what;
        }
        return switch (field) {
            case "stores" -> "Identity stores";
            case "eap", "eapCertificate", "eapKey", "eapCa", "eapRevocation", "eapCrl" -> "EAP";
            case "confirmPassword" -> "Your password";
            default -> field;
        };
    }

    // ---- Access points behind a catch-all (ADR 0077) ---------------------------------------------------------------

    private static final Map<String, String> AP_DONE = Map.of(
            "registered", "Registered. The servers answer it within seconds.",
            "blocked", "Blocked. The servers answer it nothing from within seconds.",
            "unblocked", "Unblocked: registered again.",
            "renamed", "Renamed.",
            "removed", "Removed from the register: a new access point again.",
            "imported", "Imported. The servers apply it within seconds.");

    @Inject
    AccessPoints accessPoints;

    /** The entries of a listing that tell their devices apart by the MAC in Called-Station-Id. */
    private static List<NasClients.Entry> byMac(NasClients.Listing nas) {
        return nas.entries().stream()
                .filter(e -> e.settings().getOrDefault("identity", "").contains("called-station-id"))
                .toList();
    }

    /** One of {@code name}'s entries that lists access points; else 404. */
    private String apEntry(String name, String entry) {
        checked(name);
        NasClients.Listing nas = nasClients.of(name);
        if (nas == null || !nas.ok() || byMac(nas).stream().noneMatch(e -> e.name().equals(entry))) {
            throw new NotFoundException();
        }
        return entry;
    }

    private Response apAnswer(String name, AccessPoints.Result r, String done) {
        String to = "/vservers/" + name + "/nas?" + (r.ok() ? "ap=" + done
                : "apProblem=" + java.net.URLEncoder.encode(r.message(), java.nio.charset.StandardCharsets.UTF_8));
        return Response.seeOther(URI.create(to + "#access-points")).build();
    }

    @POST
    @Path("{name}/nas/access-points/{entry}/{mac}/{action:register|block|unblock|rename|remove}")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response accessPoint(@PathParam("name") String name, @PathParam("entry") String entry,
            @PathParam("mac") String mac, @PathParam("action") String action, @FormParam("apName") String apName) {
        String e = apEntry(name, entry);
        String n = apName == null ? "" : apName;
        AccessPoints.Result r = switch (action) {
            case "register" -> accessPoints.register(actor(), name, e, mac, n);
            case "block" -> accessPoints.block(actor(), name, e, mac, n);
            case "unblock" -> accessPoints.unblock(actor(), name, e, mac, n);
            case "rename" -> accessPoints.rename(actor(), name, e, mac, n);
            default -> accessPoints.forget(actor(), name, e, mac);
        };
        return apAnswer(name, r, switch (action) {
            case "register" -> "registered";
            case "block" -> "blocked";
            case "unblock" -> "unblocked";
            case "rename" -> "renamed";
            default -> "removed";
        });
    }

    @POST
    @Path("{name}/nas/access-points/{entry}/import")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response importAccessPoints(@PathParam("name") String name, @PathParam("entry") String entry,
            @FormParam("csv") String csv) {
        return apAnswer(name, accessPoints.importCsv(actor(), name, apEntry(name, entry), csv), "imported");
    }

    /** Closes a port the virtual server moved away from, once its traffic has stopped. */
    /** A confirm page, not a browser dialog: the old port, what reached it since the move, and what stops. */
    @GET
    @Path("{name}/ports/{port}/close")
    @RolesAllowed(Roles.ADMIN)
    public Object closePortForm(@PathParam("name") String name, @PathParam("port") int port) {
        checked(name);
        VirtualServers.Reading reading = servers.one(name);
        VirtualServers.VirtualServer v = reading.ok() ? reading.servers().getFirst() : null;
        VirtualServers.Port old = v == null ? null
                : v.draining().stream().filter(p -> p.port() == port).findFirst().orElse(null);
        if (old == null) { // closed meanwhile, or no such old port: back to where it would show
            return Response.seeOther(URI.create("/vservers/" + name)).build();
        }
        String now = v.current().stream().filter(p -> p.kind().equals(old.kind())).map(VirtualServers.Port::label)
                .findFirst().orElse(null);
        return closePortPage.data("name", name).data("old", old).data("now", now);
    }

    @POST
    @Path("{name}/ports/{port}/close")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object closePort(@PathParam("name") String name, @PathParam("port") int port) {
        checked(name);
        String problem = writes.closePort(actor(), name, port);
        if (problem == null) {
            return Response.seeOther(URI.create("/vservers/" + name + "?done=closed")).build();
        }
        return tab(name, "general", null).data("problem", problem);
    }

    // ---- Delete (VS2) ---------------------------------------------------------------------------------------------

    @GET
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance deleteForm(@PathParam("name") String name) {
        return deletePage(editable(name), null);
    }

    @POST
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object delete(
            @PathParam("name") String name,
            @FormParam("version") long version,
            @FormParam("typed") String typed,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = editable(name);
        if (!name.equals(typed == null ? "" : typed.trim())) {
            writes.refusedDelete(actor(), name); // a wrong name leaves a trace, as a wrong password does
            return deletePage(v, "Type " + name + " to confirm.");
        }
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code, "delete virtual server " + name)) {
            return deletePage(v, "That password or code is not right.");
        }
        if (v.version() != version) {
            return deletePage(v, conflict(name));
        }
        VirtualServerWrites.Outcome o = writes.delete(actor, name, version);
        if (!o.ok()) {
            return deletePage(v, o.conflict() ? conflict(name) : o.message());
        }
        return Response.seeOther(URI.create("/vservers?deleted=" + name)).build();
    }

    private TemplateInstance deletePage(VirtualServers.VirtualServer v, String problem) {
        VirtualServerWrites.Impact impact = writes.impact(v.name());
        return deletePage.data("name", v.name())
                .data("v", v)
                .data("impact", impact)
                .data("ports", inPortOrder(withDraining(impact.ports(), v)))
                .data("problem", problem)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    // ---- The catch-all's secret: rotate with an overlap, end the overlap (VS4) -------------------------------------

    @GET
    @Path("{name}/rotate")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance rotateForm(@PathParam("name") String name) {
        return secretPage(withCatchAll(name), "rotate", null);
    }

    @POST
    @Path("{name}/rotate")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object rotate(
            @PathParam("name") String name,
            @FormParam("overlap") String overlap,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = withCatchAll(name);
        String chosen = java.util.Set.of("24h", "7d", "0s").contains(overlap) ? overlap : "24h";
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code, "rotate the catch-all secret of virtual server " + name)) {
            return secretPage(v, "rotate", "That password or code is not right.");
        }
        VirtualServerWrites.Outcome o = writes.rotate(actor, name, chosen);
        if (!o.ok()) {
            return secretPage(v, "rotate", o.message());
        }
        Map<String, String> kept = new java.util.HashMap<>();
        kept.put("secret", o.written().secret());
        if (o.written().previousUntil() != null && !chosen.equals("0s")) {
            kept.put("until", o.written().previousUntil());
        }
        shownOnce.keep(session(), "rotated/" + name, kept, Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/rotated")).build();
    }

    /** After a rotation: the new secret this once, and until when the old one still works. */
    @GET
    @Path("{name}/rotated")
    @RolesAllowed(Roles.ADMIN)
    public Response rotated(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = withCatchAll(name);
        Map<String, String> kept = shownOnce.take(session(), "rotated/" + name, Instant.now());
        String until = kept.get("until");
        TemplateInstance page = secretPage(v, "rotated", null)
                .data("secret", kept.get("secret"))
                .data("until", until != null ? untilText(until) : v.previousUntilText());
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("{name}/end-overlap")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance endOverlapForm(@PathParam("name") String name) {
        return secretPage(withCatchAll(name), "end", null);
    }

    @POST
    @Path("{name}/end-overlap")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object endOverlap(
            @PathParam("name") String name, @FormParam("password") String password, @FormParam("code") String code) {
        VirtualServers.VirtualServer v = withCatchAll(name);
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code, "end the catch-all secret overlap of virtual server " + name)) {
            return secretPage(v, "end", "That password or code is not right.");
        }
        VirtualServerWrites.Outcome o = writes.endOverlap(actor, name);
        if (!o.ok()) {
            return secretPage(v, "end", o.message());
        }
        return Response.seeOther(URI.create("/vservers/" + name + "?done=overlap")).build();
    }

    private TemplateInstance secretPage(VirtualServers.VirtualServer v, String mode, String problem) {
        return secretPage.data("name", v.name())
                .data("v", v)
                .data("mode", mode)
                .data("problem", problem)
                .data("secret", null)
                .data("until", null)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    // ---- Its own API token: rotate with an overlap, end the overlap (ADR 0074, V4c amended) ------------------------

    @Inject
    @Location("vserver-token")
    Template tokenPage;

    @GET
    @Path("{name}/api-token")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance tokenForm(@PathParam("name") String name) {
        return tokenPage(editable(name), "rotate", null);
    }

    @POST
    @Path("{name}/api-token")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object rotateToken(@PathParam("name") String name, @FormParam("overlap") String overlap,
            @FormParam("password") String password, @FormParam("code") String code) {
        VirtualServers.VirtualServer v = editable(name);
        String chosen = java.util.Set.of("24h", "7d", "0s").contains(overlap) ? overlap : "24h";
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code, "rotate the API token of virtual server " + name)) {
            return tokenPage(v, "rotate", "That password or code is not right.");
        }
        VirtualServerWrites.Outcome o = writes.rotateToken(actor, name, chosen);
        if (!o.ok()) {
            return tokenPage(v, "rotate", o.message());
        }
        Map<String, String> kept = new java.util.HashMap<>();
        kept.put("token", o.written().secret());
        if (o.written().previousUntil() != null) {
            kept.put("until", o.written().previousUntil());
        }
        shownOnce.keep(session(), "token/" + name, kept, Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/api-token/rotated")).build();
    }

    /** After a rotation: the new token this once, and until when the old one still works. */
    @GET
    @Path("{name}/api-token/rotated")
    @RolesAllowed(Roles.ADMIN)
    public Response tokenRotated(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = editable(name);
        Map<String, String> kept = shownOnce.take(session(), "token/" + name, Instant.now());
        String until = kept.get("until");
        TemplateInstance page = tokenPage(v, "rotated", null)
                .data("token", kept.get("token"))
                .data("until", until != null ? untilText(until) : null);
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("{name}/api-token/end-overlap")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance tokenEndForm(@PathParam("name") String name) {
        return tokenPage(editable(name), "end", null);
    }

    @POST
    @Path("{name}/api-token/end-overlap")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object endTokenOverlap(
            @PathParam("name") String name, @FormParam("password") String password, @FormParam("code") String code) {
        VirtualServers.VirtualServer v = editable(name);
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code, "end the API token overlap of virtual server " + name)) {
            return tokenPage(v, "end", "That password or code is not right.");
        }
        VirtualServerWrites.Outcome o = writes.endTokenOverlap(actor, name);
        if (!o.ok()) {
            return tokenPage(v, "end", o.message());
        }
        return Response.seeOther(URI.create("/vservers/" + name + "/acct?done=token-overlap")).build();
    }

    private TemplateInstance tokenPage(VirtualServers.VirtualServer v, String mode, String problem) {
        return tokenPage.data("name", v.name())
                .data("v", v)
                .data("mode", mode)
                .data("problem", problem)
                .data("token", null)
                .data("until", null)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    /** A virtual server of the database with a catch-all: the only ones with a secret to rotate. */
    private VirtualServers.VirtualServer withCatchAll(String name) {
        VirtualServers.VirtualServer v = editable(name);
        if (!v.catchAll()) {
            throw new NotFoundException();
        }
        return v;
    }

    private static String untilText(String iso) {
        try {
            return java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm 'UTC'", java.util.Locale.ENGLISH)
                    .withZone(java.time.ZoneOffset.UTC)
                    .format(Instant.parse(iso));
        } catch (java.time.format.DateTimeParseException e) {
            return iso;
        }
    }

    // ---- NAS clients (VS3) ----------------------------------------------------------------------------------------

    @GET
    @Path("{name}/nas/new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasNew(@PathParam("name") String name, @QueryParam("address") String address,
            @QueryParam("entry") String entry) {
        VirtualServers.VirtualServer v = existing(name);
        NasClientForm form = address == null && entry == null ? NasClientForm.fresh()
                : NasClientForm.prefilled(entry, address); // "+ Add as NAS client" of an unknown sender
        return nasForm(v, form, true, null, List.of(), null);
    }

    @POST
    @Path("{name}/nas/new")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasCreate(@PathParam("name") String name, @BeanParam NasFields f) {
        VirtualServers.VirtualServer v = existing(name);
        NasClientForm form = f.form(null);
        NasClientForm.Offer offer = NasClientForm.Offer.of(v);
        List<VirtualServerForm.Problem> problems = form.check(true, offer);
        if (!problems.isEmpty()) {
            return nasForm(v, form, true, null, problems, null);
        }
        NasClients.Outcome o = nasClients.create(actor(), name, form, offer);
        if (!o.ok()) {
            return nasForm(v, form, true, null, whoHasIt(o.problems(), v.name(), form, null), o.message());
        }
        shownOnce.keep(session(), "nas/" + form.name(), o.secrets(), Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/nas/" + form.name() + "/added" + fromQuery())).build();
    }

    /** The servers' "duplicate address", with who has it: "10.0.9.92 is already the address of rv-e2e-sw". */
    private List<VirtualServerForm.Problem> whoHasIt(List<VirtualServerForm.Problem> problems, String vs,
            NasClientForm form, String self) {
        if (problems.stream().noneMatch(p -> p.message().contains("duplicate address"))) {
            return problems;
        }
        NasClients.Listing l = nasClients.of(vs);
        String holder = l == null || !l.ok() ? null : l.entries().stream()
                .filter(x -> !x.name().equals(self) && x.address().equalsIgnoreCase(form.address().strip()))
                .map(NasClients.Entry::name).findFirst().orElse(null);
        return problems.stream().map(p -> !p.message().contains("duplicate address") ? p
                : new VirtualServerForm.Problem(p.field(), holder == null
                        ? form.address().strip() + " is already the address of another NAS client of " + vs
                        : form.address().strip() + " is already the address of " + holder + ", a NAS client of " + vs
                                + ": a device has one entry"))
                .toList();
    }

    /** Edit NAS client: what saving would change, as the form stands; refreshed while it is filled in. */
    @POST
    @Path("{name}/nas/{entry}/changes")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance nasChangesPart(@PathParam("name") String name, @PathParam("entry") String entry,
            @BeanParam NasFields f) {
        VirtualServers.VirtualServer v = existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        return nasChangesPart.data("nasChanges", nasChanges(e, f.form(entry), NasClientForm.Offer.of(v)));
    }

    /**
     * What a save does to the secrets the client has now, in words ({@code replace the shared secret}, {@code remove
     * the TACACS+ key}): either cuts the device off, so either asks for the password. A first secret does not.
     */
    static List<String> securedSecrets(NasClients.Entry e, NasClientForm form, NasClientForm.Offer offer) {
        List<String> out = new java.util.ArrayList<>();
        form.generate(false, e.secrets(), offer).stream().filter(e.secrets()::contains)
                .forEach(k -> out.add("replace the " + (k.equals("tacacs.key") ? "TACACS+ key" : "shared secret")));
        form.drop(e.secrets(), offer)
                .forEach(k -> out.add("remove the " + (k.equals("tacacs.key") ? "TACACS+ key" : "shared secret")));
        return out;
    }

    /** The same comparison the audit log records after saving: each setting from what to what, and its secrets. */
    static List<AuthChanges.Change> nasChanges(NasClients.Entry e, NasClientForm form, NasClientForm.Offer offer) {
        List<AuthChanges.Change> out = new java.util.ArrayList<>();
        Map<String, String> after = form.settings(e.settings(), e.virtualServer());
        NasClients.readableChanges(e.settings(), after).forEach((what, change) -> out.add(switch (change) {
            case "added" -> new AuthChanges.Change("added", what);
            case "removed" -> new AuthChanges.Change("removed", what);
            default -> new AuthChanges.Change("changed", what + ": " + change);
        }));
        for (String k : form.generate(false, e.secrets(), offer)) {
            out.add(new AuthChanges.Change(e.secrets().contains(k) ? "changed" : "added", VirtualServerForm.words(k)
                    + (e.secrets().contains(k) ? ": a new one, shown once" : ", shown once")));
        }
        for (String k : form.drop(e.secrets(), offer)) {
            out.add(new AuthChanges.Change("removed", VirtualServerForm.words(k)));
        }
        if (!securedSecrets(e, form, offer).isEmpty()) {
            out.add(new AuthChanges.Change("asks", "saving asks for your password: a secret the device uses is replaced"
                    + " or removed, and the device is cut off until it is set up again"));
        }
        return out;
    }

    /** The device's configuration for the form as it is now: the Add and Edit pages ask again on every change. */
    @POST
    @Path("{name}/nas/device")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance nasDevice(@PathParam("name") String name, @BeanParam NasFields f,
            @FormParam("editing") String editing) {
        VirtualServers.VirtualServer v = existing(name);
        NasClientForm form = f.form(null);
        boolean edit = editing != null && !editing.isEmpty();
        java.util.Set<String> has = !edit ? java.util.Set.of() : nasClients.of(name).entries().stream()
                .filter(x -> x.name().equals(form.name())).findFirst().map(NasClients.Entry::secrets)
                .orElse(java.util.Set.of()); // a secret it gets for the first time is made on saving
        return nasDevicePart.data("f", form).data("editing", edit).data("hadSecrets", !has.isEmpty())
                .data("removesSecret", edit && !form.drop(has, NasClientForm.Offer.of(v)).isEmpty())
                .data("deviceSnippet", DeviceSnippet.of(v, form, Map.of(), edit, has));
    }

    /** After Add (or a new secret): the secrets this once, and what to set on the device. */
    @GET
    @Path("{name}/nas/{entry}/added")
    @RolesAllowed(Roles.ADMIN)
    public Response nasAdded(@PathParam("name") String name, @PathParam("entry") String entry,
            @QueryParam("changed") String changed) {
        VirtualServers.VirtualServer v = existing(name);
        NasClients.Entry e = entry(name, entry);
        Map<String, String> secrets = shownOnce.take(session(), "nas/" + entry, Instant.now());
        TemplateInstance page = nasAddedPage.data("name", name)
                // after an edit: "secret" a new one replaced the old, "first" one it had none of; else a new client
                .data("changed", "secret".equals(changed) || "first".equals(changed) ? changed : null)
                .data("back", nasBack(name))
                .data("navSection", fromNas() ? "/nas" : "")
                .data("v", v)
                .data("e", e)
                .data("secret", secrets.get("secret"))
                .data("tacacsKey", secrets.get("tacacs.key"))
                .data("hasSecrets", !e.secrets().isEmpty())
                .data("deviceSnippet", DeviceSnippet.of(v, NasClientForm.of(e.name(), e.settings(), e.secrets()), secrets))
                .data("shown", !secrets.isEmpty());
        return Response.ok(page).header("Cache-Control", "no-store").build();
    }

    @GET
    @Path("{name}/nas/{entry}/edit")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasEditForm(@PathParam("name") String name, @PathParam("entry") String entry) {
        VirtualServers.VirtualServer v = existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        return nasForm(v, NasClientForm.of(entry, e.settings(), e.secrets()), false, e, List.of(), null);
    }

    @POST
    @Path("{name}/nas/{entry}/edit")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasEdit(
            @PathParam("name") String name,
            @PathParam("entry") String entry,
            @BeanParam NasFields f,
            @FormParam("version") long version,
            @FormParam("confirmPassword") String password,
            @FormParam("code") String code) {
        VirtualServers.VirtualServer v = existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        NasClientForm form = f.form(entry);
        NasClientForm.Offer offer = NasClientForm.Offer.of(v);
        List<VirtualServerForm.Problem> problems = form.check(false, offer);
        if (!problems.isEmpty()) {
            return nasForm(v, form, false, e, problems, null);
        }
        if (e.version() != version) {
            return nasForm(v, form, false, e, List.of(), "Someone changed " + entry + " while you were editing it."
                    + " Your changes are below and were not saved: open it again to see theirs.");
        }
        if (nasChanges(e, form, offer).isEmpty()) { // nothing to send, nothing to record
            return Response.seeOther(URI.create(fromNas() ? "/nas?selected=" + entry + "&vs=" + name + "&unchanged="
                    + entry : "/vservers/" + name + "/nas?unchanged=" + entry)).build();
        }
        // replacing or removing a secret it has cuts the device off: the password every time, as Delete
        List<String> replaced = securedSecrets(e, form, offer);
        Operators.Actor actor = actor();
        if (!replaced.isEmpty()) {
            if (password == null || password.isEmpty()) {
                return nasForm(v, form, false, e, List.of(), null).data("confirm", true);
            }
            if (!operators.confirm(actor, password, code, String.join(" and ", replaced)
                    + " of NAS client " + entry + " of virtual server " + name)) {
                return nasForm(v, form, false, e, List.of(new VirtualServerForm.Problem("confirmPassword",
                        "That password or code is not right.")), null).data("confirm", true);
            }
        }
        NasClients.Outcome o = nasClients.replace(actor, e, form, offer);
        if (!o.ok()) {
            return nasForm(v, form, false, e, whoHasIt(o.problems(), v.name(), form, e.name()), o.message());
        }
        if (!o.secrets().isEmpty()) {
            shownOnce.keep(session(), "nas/" + entry, o.secrets(), Instant.now());
            // a first secret is not a replacement: no "the old one stopped working"
            String changed = o.secrets().keySet().stream().anyMatch(e.secrets()::contains) ? "secret" : "first";
            return Response.seeOther(URI.create("/vservers/" + name + "/nas/" + entry + "/added"
                    + (fromQuery().isEmpty() ? "?changed=" + changed : fromQuery() + "&changed=" + changed))).build();
        }
        return Response.seeOther(URI.create(fromNas() ? "/nas?selected=" + entry + "&vs=" + name + "&done=" + entry
                : "/vservers/" + name + "/nas?done=" + entry)).build();
    }

    @GET
    @Path("{name}/nas/{entry}/delete")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance nasDeleteForm(@PathParam("name") String name, @PathParam("entry") String entry) {
        existing(name);
        return nasDeletePage(name, editableEntry(name, entry), null);
    }

    @POST
    @Path("{name}/nas/{entry}/delete")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object nasDelete(
            @PathParam("name") String name,
            @PathParam("entry") String entry,
            @FormParam("version") long version,
            @FormParam("password") String password,
            @FormParam("code") String code) {
        existing(name);
        NasClients.Entry e = editableEntry(name, entry);
        Operators.Actor actor = actor();
        if (!operators.confirm(actor, password == null ? "" : password, code,
                "delete NAS client " + entry + " of virtual server " + name)) {
            return nasDeletePage(name, e, "That password or code is not right.");
        }
        if (e.version() != version) {
            return nasDeletePage(name, e, "Someone changed " + entry + " meanwhile: check it again before deleting.");
        }
        NasClients.Outcome o = nasClients.delete(actor, e);
        if (!o.ok()) {
            return nasDeletePage(name, e, o.message());
        }
        return Response.seeOther(URI.create(fromNas() ? "/nas?vs=" + name + "&deleted=" + entry
                : "/vservers/" + name + "/nas?deleted=" + entry)).build();
    }

    private TemplateInstance nasDeletePage(String name, NasClients.Entry e, String problem) {
        return nasDeletePage.data("name", name)
                .data("back", nasBack(name))
                .data("fromQuery", fromQuery())
                .data("navSection", fromNas() ? "/nas" : "")
                .data("e", e)
                .data("problem", problem)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    /** Whether a NAS page was opened from the NAS clients page ({@code ?from=nas}): it stays there, and returns. */
    private boolean fromNas() {
        return "nas".equals(request.getParam("from"));
    }

    /** Where a NAS page's Cancel and end lead: the NAS clients page it came from, or the virtual server's tab. */
    private String nasBack(String name) {
        return fromNas() ? "/nas?vs=" + name : "/vservers/" + name + "/nas";
    }

    private String fromQuery() {
        return fromNas() ? "?from=nas" : "";
    }

    private TemplateInstance nasForm(VirtualServers.VirtualServer v, NasClientForm form, boolean creating,
            NasClients.Entry e, List<VirtualServerForm.Problem> problems, String message) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        return nasFormPage.data("confirm", false)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                .data("nasChanges", creating || e == null ? List.of()
                        : nasChanges(e, form, NasClientForm.Offer.of(v)))
                .data("name", v.name())
                .data("catchAllRange", v.catchAll() ? v.settings().get("catch-all.address") : null)
                .data("editing", !creating)
                .data("back", nasBack(v.name()))
                .data("fromQuery", fromQuery())
                .data("navSection", fromNas() ? "/nas" : "")
                .data("loopbackHost", loopback(v.host()))
                .data("offer", NasClientForm.Offer.of(v))
                .data("vendors", VENDORS)
                .data("ports", Snippets.ports(v))
                .data("radsecCas", v.port("radsec").or(() -> v.port("dtls")).map(VirtualServers.Port::trustedCasText)
                        .orElse(""))
                .data("tacacsCas", v.port("tacacs-tls").map(VirtualServers.Port::trustedCasText).orElse(""))
                .data("deviceSnippet", DeviceSnippet.of(v, form, Map.of(), !creating,
                        e == null ? java.util.Set.of() : e.secrets()))
                .data("hadSecrets", e != null && !e.secrets().isEmpty())
                .data("removesSecret", e != null && !form.drop(e.secrets(), NasClientForm.Offer.of(v)).isEmpty())
                .data("canNewSecret", form.usesSharedSecret(NasClientForm.Offer.of(v)))
                .data("v", v)
                .data("f", form)
                .data("e", e)
                .data("creating", creating)
                .data("problems", byField)
                .data("problem", general.isEmpty() ? null : general.toString());
    }

    /** The NAS form's fields, as posted. */
    public static class NasFields {
        @FormParam("entry")
        String name;

        @FormParam("address")
        String address;

        @FormParam("vendor")
        String vendor;

        @FormParam("tacacs")
        String tacacs;

        @FormParam("radsec")
        String radsec;

        @FormParam("radsecIdentity")
        String radsecIdentity;

        @FormParam("dtls")
        String dtls;

        @FormParam("dtlsIdentity")
        String dtlsIdentity;

        @FormParam("tcp")
        String tcp;

        @FormParam("tacacsIdentity")
        String tacacsIdentity;

        @FormParam("udp")
        String udp;

        @FormParam("accessMessageAuthenticator")
        String accessMessageAuthenticator;

        @FormParam("messageAuthenticator")
        String messageAuthenticator;

        @FormParam("identity")
        String identity;

        @FormParam("idleTimeout")
        String idleTimeout;

        @FormParam("newSecret")
        String newSecret;

        @FormParam("newKey")
        String newKey;

        NasClientForm form(String fixedName) {
            return new NasClientForm(fixedName != null ? fixedName : name, address, vendor, tacacs,
                    radsec != null && !radsec.isEmpty(), radsecIdentity, dtls != null && !dtls.isEmpty(), dtlsIdentity,
                    tcp != null && !tcp.isEmpty(), tacacsIdentity, udp != null && !udp.isEmpty(), accessMessageAuthenticator,
                    messageAuthenticator, identity, idleTimeout, newSecret != null && !newSecret.isEmpty(),
                    newKey != null && !newKey.isEmpty());
        }
    }

    /** A virtual server that exists (its NAS clients' pages); 404 otherwise. */
    private VirtualServers.VirtualServer existing(String name) {
        checked(name);
        VirtualServers.Reading reading = servers.one(name);
        if (!reading.ok()) {
            throw new NotFoundException();
        }
        return reading.servers().getFirst();
    }

    /** Entry {@code entry} of virtual server {@code name}; 404 for none, or another virtual server's. */
    private NasClients.Entry entry(String name, String entry) {
        if (!NasClientForm.NAME.matcher(entry).matches()) {
            throw new NotFoundException();
        }
        NasClients.Entry e = nasClients.one(entry).orElseThrow(NotFoundException::new);
        if (!e.virtualServer().equals(name)) {
            throw new NotFoundException();
        }
        return e;
    }

    /** An entry the console may change: one of the configuration database. */
    private NasClients.Entry editableEntry(String name, String entry) {
        NasClients.Entry e = entry(name, entry);
        if (!e.fromDatabase()) {
            throw new NotFoundException(); // the file's and the catch-all are changed where they live
        }
        return e;
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** The form's fields, as posted. */
    public static class Fields {
        @FormParam("name")
        String name;

        @FormParam("radsecCertificate")
        String radsecCertificate;

        @FormParam("radsecCa")
        String radsecCa;

        @FormParam("tacacsCertificate")
        String tacacsCertificate;

        @FormParam("tacacsCa")
        String tacacsCa;

        @FormParam("radsecRevocation")
        String radsecRevocation;

        @FormParam("radsecOcspUrl")
        String radsecOcspUrl;

        @FormParam("radsecCrl")
        String radsecCrl;

        @FormParam("radsecSoftFail")
        String radsecSoftFail;

        @FormParam("tacacsRevocation")
        String tacacsRevocation;

        @FormParam("tacacsOcspUrl")
        String tacacsOcspUrl;

        @FormParam("tacacsCrl")
        String tacacsCrl;

        @FormParam("tacacsSoftFail")
        String tacacsSoftFail;

        @FormParam("host")
        String host;

        @FormParam("authPort")
        String authPort;

        @FormParam("accountingPort")
        String accountingPort;

        @FormParam("udp")
        String udp;

        @FormParam("radsec")
        String radsec;

        @FormParam("radsecPort")
        String radsecPort;

        @FormParam("dtls")
        String dtls;

        @FormParam("dtlsPort")
        String dtlsPort;

        @FormParam("tcp")
        String tcp;

        @FormParam("tcpAuthPort")
        String tcpAuthPort;

        @FormParam("tcpAccountingPort")
        String tcpAccountingPort;

        @FormParam("tacacs")
        String tacacs; // both at once, as the form had it before plain and TLS got a box each

        @FormParam("tacacsTls")
        String tacacsTls;

        @FormParam("tacacsPlain")
        String tacacsPlain;

        @FormParam("tacacsTlsPort")
        String tacacsTlsPort;

        @FormParam("tacacsPlainPort")
        String tacacsPlainPort;

        @FormParam("nasMode")
        String nasMode;

        @FormParam("catchAllAddress")
        String catchAllAddress;

        @FormParam("catchAllIdentity")
        String catchAllIdentity;

        @FormParam("catchAllVendor")
        String catchAllVendor;

        @FormParam("catchAllUnknown")
        String catchAllUnknown;

        /** The form; a transport not ticked has no ports. {@code fixedName}: Edit's, which the form cannot change. */
        VirtualServerForm form(String fixedName) {
            return new VirtualServerForm(fixedName != null ? fixedName : name, host, on(udp) ? authPort : "",
                    on(udp) ? accountingPort : "",
                    on(radsec) ? radsecPort : "", on(dtls) ? dtlsPort : "", on(tcp) ? tcpAuthPort : "",
                    on(tcp) ? tcpAccountingPort : "", on(tacacs) || on(tacacsTls) ? tacacsTlsPort : "",
                    on(tacacs) || on(tacacsPlain) ? tacacsPlainPort : "", nasMode, catchAllAddress, catchAllIdentity, catchAllVendor,
                    catchAllUnknown, radsecCertificate, radsecCa, tacacsCertificate, tacacsCa, radsecRevocation, radsecOcspUrl, radsecCrl,
                    radsecSoftFail, tacacsRevocation, tacacsOcspUrl, tacacsCrl, tacacsSoftFail);
        }

        private static boolean on(String box) {
            return box != null && !box.isEmpty();
        }
    }

    private TemplateInstance form(VirtualServerForm form, boolean creating, long version, Map<String, String> before,
            List<VirtualServerForm.Problem> problems, String message, boolean confirm) {
        Map<String, String> byField = new LinkedHashMap<>();
        StringBuilder general = new StringBuilder(message == null ? "" : message);
        for (VirtualServerForm.Problem p : problems) {
            if (p.field().isEmpty()) {
                general.append(general.isEmpty() ? "" : " ").append(p.message());
            } else {
                byField.merge(p.field(), p.message(), (a, b) -> a + "; " + b);
            }
        }
        VirtualServers.Reading all = servers.all(); // once per page: ports taken, default's address, transports
        String defaultHost = defaultHost(all);
        List<String> summary = new java.util.ArrayList<>();
        byField.forEach((field, why) -> summary.add(VirtualServerForm.label(field) + ": " + why));
        // the panel filled in as the page opens: its own checks from the start ("Not ready: name missing"), the fields
        // themselves marked only once the form was sent
        List<VirtualServerForm.Problem> checked = form.check(creating, portsOf(all, creating ? null : form.name()),
                all.transports());
        return previewData(formPage.instance(), form, creating ? null : before, creating ? null
                : nasClients.of(form.name()), checked, defaultHost).data("f", form)
                .data("pickers", CertificatePickers.of(form, certificates.page(), form.name()))
                .data("ports", form.shown(takenPorts(all)))
                .data("transports", all.transports())
                .data("summary", summary)
                .data("creating", creating)
                .data("name", form.name())
                .data("version", version)
                .data("problems", byField)
                .data("problem", general.isEmpty() ? null : general.toString())
                .data("confirm", confirm)
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                .data("hadCatchAll", before.containsKey("catch-all.address"))
                .data("defaultHost", defaultHost)
                .data("defaultLoopback", loopback(defaultHost))
                .data("hostLoopback", form.host().isEmpty() ? null : loopback(form.host()))
                .data("v", null);
    }


    private static String conflict(String name) {
        return "Someone changed " + name + " while you were editing it. Your changes are below and were not saved:"
                + " open it again to see theirs.";
    }

    /** A virtual server the console may change: one of the configuration database, all of whose settings it sees. */
    private VirtualServers.VirtualServer editable(String name) {
        checked(name);
        VirtualServers.Reading reading = servers.one(name);
        if (!reading.ok()) {
            throw new NotFoundException();
        }
        VirtualServers.VirtualServer v = reading.servers().getFirst();
        if (!v.fromDatabase() || v.hasHiddenSettings()) {
            throw new NotFoundException(); // the page offers no Edit or Delete for these
        }
        return v;
    }

    /** The address default listens on, which a virtual server without its own takes; {@code null} when unknown. */
    private static String defaultHost(VirtualServers.Reading all) {
        return all.ok()
                ? all.servers().stream().filter(VirtualServers.VirtualServer::isDefault).map(VirtualServers.VirtualServer::host)
                        .findFirst().orElse(null)
                : null;
    }

    /** {@code host} when it is a loopback address, which no NAS reaches; {@code null} otherwise. */
    static String loopback(String host) {
        return host != null && (host.startsWith("127.") || host.equals("::1") || host.equals("localhost")) ? host : null;
    }

    /** The ports the other virtual servers use, {@code 21813/udp} → their name; {@code except} left out (Edit's own). */
    private static Map<String, String> portsOf(VirtualServers.Reading all, String except) {
        Map<String, String> out = new java.util.HashMap<>();
        if (all.ok()) {
            for (VirtualServers.VirtualServer v : all.servers()) {
                if (!v.name().equals(except)) {
                    v.ports().forEach(p -> out.put(p.port() + "/" + (p.tcp() ? "tcp" : "udp"), v.name()));
                }
            }
        }
        return out;
    }

    private static Set<Integer> takenPorts(VirtualServers.Reading all) {
        Set<Integer> taken = new HashSet<>();
        if (all.ok()) {
            all.servers().forEach(v -> v.ports().forEach(p -> taken.add(p.port())));
        }
        return taken;
    }

    private static void checked(String name) {
        if (!NAME.matcher(name).matches()) {
            throw new NotFoundException();
        }
    }

    private boolean admin() {
        return identity.hasRole(Roles.ADMIN);
    }

    private String session() {
        return identity.getAttribute(SessionMechanism.SESSION);
    }

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(), session(), address,
                identity.getAttribute(SessionMechanism.STEP_UP_AT));
    }
}
