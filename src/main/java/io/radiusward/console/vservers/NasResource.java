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
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Every NAS client, of every virtual server, in one list (the mockup's NAS clients page): filtered by virtual server,
 * vendor, transport and where it is kept, one shown beside the list. Each belongs to its virtual server: adding,
 * changing and deleting one happens there, on that virtual server's NAS clients pages, so its ports, transports and
 * certificates are the ones offered.
 */
@Path("/nas")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class NasResource {

    @Inject
    NasClients nasClients;

    @Inject
    VirtualServers servers;

    @Inject
    SecurityIdentity identity;

    @Inject
    @Location("nas")
    Template page;

    @Inject
    @Location("nas-new")
    Template newPage;

    /** The filters as chosen; an empty one lets every entry through. */
    public record Filter(String q, String vs, String vendor, String transport, String source, String activity) {

        public Filter {
            q = q == null ? "" : q.trim();
            vs = vs == null ? "" : vs;
            vendor = vendor == null ? "" : vendor;
            transport = transport == null ? "" : transport;
            source = source == null ? "" : source;
            activity = activity == null ? "" : activity;
        }

        boolean keeps(NasClients.Entry e) {
            String needle = q.toLowerCase(Locale.ROOT);
            return (q.isEmpty() || e.name().toLowerCase(Locale.ROOT).contains(needle)
                            || e.address().toLowerCase(Locale.ROOT).contains(needle))
                    && (vs.isEmpty() || vs.equals(e.virtualServer()))
                    && (vendor.isEmpty() || vendor.equals(e.vendor()))
                    && (transport.isEmpty() || e.transportList().contains(transport))
                    && (source.isEmpty() || source.equals(e.keptIn()))
                    && (activity.isEmpty() || activity.equals("silent") && e.activity().silent()
                            || activity.equals("never") && e.activity().never());
        }

        public boolean any() {
            return !q.isEmpty() || !vs.isEmpty() || !vendor.isEmpty() || !transport.isEmpty() || !source.isEmpty()
                    || !activity.isEmpty();
        }

        /** The query string of these filters, to keep them when one entry is selected. */
        public String query() {
            StringBuilder out = new StringBuilder();
            Map<String, String> m = new TreeMap<>(Map.of("q", q, "vs", vs, "vendor", vendor, "transport", transport,
                    "source", source, "activity", activity));
            m.forEach((k, v) -> {
                if (!v.isEmpty()) {
                    out.append('&').append(k).append('=').append(java.net.URLEncoder.encode(v,
                            java.nio.charset.StandardCharsets.UTF_8));
                }
            });
            return out.toString();
        }

        /** The list with these filters. */
        public String list() {
            return list(query());
        }

        static String list(String query) {
            return query.isEmpty() ? "/nas" : "/nas?" + (query.startsWith("&") ? query.substring(1) : query);
        }
    }

    /** What the cards at the top count. */
    public record Counts(int total, int inFile, int inDatabase, int catchAlls, int withoutMessageAuthenticator,
            int notApplied, long unknownPackets, String unknownMost, List<String> silent, int never,
            boolean activityKnown) {

        /** The silent clients past the two named on the tile. */
        public int silentMore() {
            return Math.max(0, silent.size() - 2);
        }
    }

    @GET
    public TemplateInstance list(@QueryParam("q") String q, @QueryParam("vs") String vs,
            @QueryParam("vendor") String vendor, @QueryParam("transport") String transport,
            @QueryParam("source") String source, @QueryParam("activity") String activity,
            @QueryParam("selected") String selected, @QueryParam("done") String done,
            @QueryParam("deleted") String deleted, @QueryParam("unchanged") String unchanged) {
        Filter filter = new Filter(q, vs, vendor, transport, source, activity);
        NasClients.Listing all = nasClients.of(null);
        VirtualServers.Reading reading = servers.all();
        List<NasClients.Entry> entries = new ArrayList<>(all.ok() ? all.entries() : List.of());
        entries.sort(Comparator.comparing(NasClients.Entry::virtualServer).thenComparing(NasClients.Entry::name));
        List<NasClients.Entry> shown = entries.stream().filter(filter::keeps).toList();
        NasClients.Entry chosen = selected == null ? null
                : entries.stream().filter(e -> e.name().equals(selected)).findFirst().orElse(null);
        NasClients.Unknowns unknowns = nasClients.unknown();
        long unknown = 0;
        String most = "";
        long mostCount = 0;
        for (NasClients.Unknown u : unknowns.senders()) {
            unknown += u.requests();
            if (u.requests() > mostCount) {
                mostCount = u.requests();
                most = u.address();
            }
        }
        if (unknowns.problem() != null && reading.ok()) { // an older server: its count per virtual server only
            for (VirtualServers.VirtualServer v : reading.servers()) {
                unknown += v.unknownNas();
            }
        }
        List<NasClients.Entry> counted = filter.any() ? shown : entries; // the tiles follow the filters
        Counts counts = new Counts(counted.size(),
                (int) counted.stream().filter(e -> e.keptIn().equals("file")).count(),
                (int) counted.stream().filter(e -> e.keptIn().equals("database")).count(),
                (int) counted.stream().filter(NasClients.Entry::catchAll).count(),
                (int) counted.stream().filter(e -> !e.messageAuthenticatorOnLogins()).count(),
                (int) counted.stream().filter(e -> !e.applied()).count(), unknown, most,
                counted.stream().filter(e -> e.activity().silent()).map(NasClients.Entry::name).toList(),
                (int) counted.stream().filter(e -> e.activity().never()).count(),
                entries.stream().anyMatch(e -> e.activity().known()));
        String rotationUntil = null;
        if (chosen != null && chosen.catchAll() && chosen.rotating()) { // the list does not carry it: its own answer
            VirtualServers.Reading one = servers.one(chosen.virtualServer());
            rotationUntil = one.ok() ? one.servers().getFirst().previousUntilText() : null;
        }
        String notice = done != null && NasClientForm.NAME.matcher(done).matches()
                ? "Saved " + done + ". The servers apply it within seconds, without a restart."
                : deleted != null && NasClientForm.NAME.matcher(deleted).matches()
                        ? deleted + " is deleted: the servers stop answering it within seconds."
                        : unchanged != null && NasClientForm.NAME.matcher(unchanged).matches()
                                ? "Nothing to save: " + unchanged + " is as it was." : null;
        return page.data("filter", filter)
                .data("notice", notice)
                .data("rotationUntil", rotationUntil)
                .data("problem", all.ok() ? null : all.problem())
                .data("unknowns", unknowns)
                .data("entries", shown)
                .data("most", SelectedNasResource.MOST)
                .data("picks", identity.hasRole(Roles.ADMIN) && shown.stream().anyMatch(NasClients.Entry::editable))
                .data("total", entries.size())
                .data("chosen", chosen)
                .data("counts", counts)
                .data("virtualServers", reading.ok()
                        ? reading.servers().stream().map(VirtualServers.VirtualServer::name).toList()
                        : List.of())
                .data("vendors", new TreeSet<>(entries.stream().map(NasClients.Entry::vendor)
                        .filter(v -> !v.isEmpty()).toList()))
                .data("transports", List.of("UDP", "RadSec", "DTLS", "TCP", "TACACS+ (TLS)", "TACACS+ (plain)"))
                .data("admin", identity.hasRole(Roles.ADMIN))
                .data("operator", identity.hasRole(Roles.OPERATOR))
                .data("databaseServers", reading.ok() && reading.servers().stream().anyMatch(
                        VirtualServers.VirtualServer::fromDatabase));
    }

    /** "+ Add NAS client": which virtual server it is for, then that virtual server's Add form. */
    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public Object add(@QueryParam("vs") String vs, @QueryParam("q") String q) {
        VirtualServers.Reading reading = servers.all();
        String search = q == null ? "" : q.strip().toLowerCase(java.util.Locale.ROOT);
        if (vs != null && !vs.isEmpty() && reading.ok()
                && reading.servers().stream().anyMatch(v -> v.name().equals(vs))) {
            return Response.seeOther(URI.create("/vservers/" + vs + "/nas/new")).build();
        }
        return newPage.data("virtualServers", !reading.ok() ? List.of() : reading.servers().stream()
                        .filter(v -> search.isEmpty() || v.name().toLowerCase(java.util.Locale.ROOT).contains(search))
                        .toList())
                .data("q", q == null ? "" : q.strip())
                .data("all", reading.ok() ? reading.servers().size() : 0)
                .data("problem", reading.ok() ? null : reading.problem());
    }
}
