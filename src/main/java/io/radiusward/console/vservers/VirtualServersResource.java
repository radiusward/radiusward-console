/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Virtual servers (ADR 0074 on the server): the list, each one's tabs, closing a port it moved away from, and Delete
 * with what it stops. Those of the servers' configuration file stay read-only. Opening one never changes the top bar's
 * scope. Its other pages: {@link VirtualServerEditResource}, {@link VirtualServerAuthResource},
 * {@link VirtualServerLimitsResource}, {@link VirtualServerNasResource}, {@link VirtualServerAccessPointsResource} and
 * {@link VirtualServerSecretsResource}.
 */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServersResource {

    /** The list's chips: which servers each keeps. */
    static final List<String> SHOWS = List.of("warnings", "sessions", "file", "own");

    @Inject
    VirtualServers servers;

    @Inject
    VirtualServerWrites writes;

    @Inject
    NasClients nasClients;

    @Inject
    VirtualServerAccounting accounting;

    @Inject
    Acting acting;

    @Inject
    AccessPoints accessPoints;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    VirtualServerTabs tabs;

    @Inject
    @Location("vservers")
    Template list;

    @Inject
    @Location("vservers-table")
    Template table;

    @Inject
    @Location("vserver-delete")
    Template deletePage;

    @Inject
    @Location("vserver-close-port")
    Template closePortPage;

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
        return listed(list, q, show).data("admin", lookup.admin())
                .data("deleted", deleted != null && VirtualServerLookup.NAME.matcher(deleted).matches() ? deleted : null);
    }

    /** The table alone, refreshed by the page every 10 seconds. */
    @GET
    @Path("table")
    public TemplateInstance table(@QueryParam("q") String q, @QueryParam("show") String show) {
        return listed(table, q, show);
    }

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
            io.radiusward.console.audit.AuditLog.Stored s = tabs.lastChange(v.name());
            if (s != null) {
                changed.put(v.name(), tabs.lastChangeText(s));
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
        return tabs.tab(name, "general", null).data("done", done == null ? null : VirtualServerTabs.DONE.get(done));
    }

    @GET
    @Path("{name}/nas")
    public TemplateInstance nasTab(
            @PathParam("name") String name, @QueryParam("done") String done, @QueryParam("deleted") String deleted,
            @QueryParam("unchanged") String unchanged,
            @QueryParam("q") String q, @QueryParam("activity") String activity, @QueryParam("apq") String apq,
            @QueryParam("aps") String aps, @QueryParam("ap") String ap, @QueryParam("apProblem") String apProblem) {
        TemplateInstance page = tabs.tab(name, "nas", null);
        NasClients.Listing nas = nasClients.of(name);
        // the access points behind each entry that tells them apart by MAC (ADR 0077): its catch-all, mostly
        String apState = aps == null || !java.util.Set.of("registered", "new", "blocked", "silent").contains(aps) ? ""
                : aps;
        String apSearch = apq == null ? "" : apq.strip();
        List<AccessPoints.Listing> apLists = nas == null || !nas.ok() ? List.of()
                : VirtualServerAccessPointsResource.byMac(nas).stream().map(e -> accessPoints.of(e.name(), apSearch, apState)).toList();
        page.data("apLists", apLists)
                .data("apState", apState)
                .data("apSearch", apSearch)
                .data("apQuery", apSearch.isEmpty() ? "" : "&apq=" + java.net.URLEncoder.encode(apSearch,
                        java.nio.charset.StandardCharsets.UTF_8))
                .data("apDone", ap == null ? null : VirtualServerAccessPointsResource.AP_DONE.get(ap))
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
    @Path("{name}/authz")
    public TemplateInstance authorization(@PathParam("name") String name, @QueryParam("user") String user,
            @QueryParam("done") String done) {
        return tabs.authzTab(name, user, done);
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

    /** Closes a port the virtual server moved away from, once its traffic has stopped. */
    /** A confirm page, not a browser dialog: the old port, what reached it since the move, and what stops. */
    @GET
    @Path("{name}/ports/{port}/close")
    @RolesAllowed(Roles.ADMIN)
    public Object closePortForm(@PathParam("name") String name, @PathParam("port") int port) {
        VirtualServerLookup.checked(name);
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
        VirtualServerLookup.checked(name);
        String problem = writes.closePort(acting.actor(), name, port);
        if (problem == null) {
            return Response.seeOther(URI.create("/vservers/" + name + "?done=closed")).build();
        }
        return tabs.tab(name, "general", null).data("problem", problem);
    }

    // ---- Delete (VS2) ---------------------------------------------------------------------------------------------

    @GET
    @Path("{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance deleteForm(@PathParam("name") String name) {
        return deletePage(lookup.editable(name), null);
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
        VirtualServers.VirtualServer v = lookup.editable(name);
        if (!name.equals(typed == null ? "" : typed.trim())) {
            writes.refusedDelete(acting.actor(), name); // a wrong name leaves a trace, as a wrong password does
            return deletePage(v, "Type " + name + " to confirm.");
        }
        Acting.Confirmation you = acting.confirm(password, code, "delete virtual server " + name);
        if (!you.ok()) {
            return deletePage(v, you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        if (v.version() != version) {
            return deletePage(v, VirtualServerLookup.conflict(name));
        }
        VirtualServerWrites.Outcome o = writes.delete(actor, name, version);
        if (!o.ok()) {
            return deletePage(v, o.conflict() ? VirtualServerLookup.conflict(name) : o.message());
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
                .data("needsCode", acting.needsCode());
    }

    @GET
    @Path("{name}/{tab:auth|acct}")
    public TemplateInstance tab(@PathParam("name") String name, @PathParam("tab") String tab,
            @QueryParam("done") String done) {
        return tabs.tab(name, tab, done);
    }
}
