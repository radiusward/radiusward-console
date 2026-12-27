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
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.TreeSet;

/**
 * The Realms and pools page (the mockups realms.html, realms-pool.html, realms-vs.html; S13): proxy realms with where
 * they go and how they stand on every RADIUS server, their home servers with Drain and Resume, and the IP pools with how
 * full they are; one realm or pool opened beside the lists. The configuration file's are read-only. A realm is added,
 * edited and deleted in {@link RealmEditResource}, a pool and its leases in {@link PoolsResource}.
 */
@Path("/realms")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class RealmsResource {

    @Inject
    Realms realms;

    @Inject
    VirtualServers servers;

    @Inject
    Acting acting;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    RealmsPages pages;

    @Inject
    @Location("realms")
    Template page;

    /** What a done action says, {@code {n}} its object's name. */
    static final java.util.Map<String, String> DONE = java.util.Map.ofEntries(
            java.util.Map.entry("pool-added", "Pool {n} added. The servers take it within seconds, without a restart."),
            java.util.Map.entry("drained", "Home server {n} drained: no new request goes to it, on every server within seconds. Its status"
                    + " checks go on."),
            java.util.Map.entry("resumed", "Home server {n} resumed: back in its server group."),
            java.util.Map.entry("released", "{n} released: the address is free for the next login."),
            java.util.Map.entry("pool-changed", "Pool {n} changed. The servers take it within seconds, without a restart."),
            java.util.Map.entry("pool-deleted", "Pool {n} deleted. Users with Pool-Name := {n} get no address from it any more."),
            java.util.Map.entry("realm-added", "Realm {n} added. The servers forward it within seconds, without a restart."),
            java.util.Map.entry("realm-changed", "Realm {n} changed. The servers take it within seconds, without a restart."),
            java.util.Map.entry("realm-deleted", "Realm {n} deleted. Its logins are decided here again, within seconds."),
            java.util.Map.entry("pool-unchanged", "Nothing changed in pool {n}: nothing was saved."),
            java.util.Map.entry("realm-unchanged", "Nothing changed in realm {n}: nothing was saved."));

    /** {@code done}'s words with {@code name} in them; without a name, the object's kind alone. */
    static String doneText(String done, String name) {
        String t = DONE.get(done);
        if (t == null) {
            return null;
        }
        return name == null || name.isBlank() ? t.replace(" {n}", "").replace("{n} ", "").replace("{n}", "it")
                : t.replace("{n}", name);
    }

    @jakarta.ws.rs.POST
    @Path("homes/{name}/{action:drain|resume}")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public jakarta.ws.rs.core.Response home(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("action") String action, @jakarta.ws.rs.FormParam("back") String back) {
        boolean drain = action.equals("drain");
        Realms.Done d = realms.drain(acting.actor(), name, drain);
        String address = realms.page().homes().stream().filter(h -> h.name().equals(name)).findFirst()
                .map(Realms.HomeRow::address).orElse(name);
        return RealmsPages.answer("/realms?" + RealmsPages.filter(back) + "name=" + URLEncoder.encode(address, StandardCharsets.UTF_8) + "&",
                d, drain ? "drained" : "resumed");
    }

    @GET
    @Path("homes/{name}/drain")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance confirmDrain(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("back") String back) {
        List<RealmsPages.Hidden> fields = back == null || back.isBlank() ? List.of() : List.of(new RealmsPages.Hidden("back", back));
        Realms.Page p = realms.page();
        Realms.HomeRow home = p.homes().stream().filter(h -> h.name().equals(name)).findFirst().orElse(null);
        String address = home == null ? name : home.address() + " (" + name + ")";
        List<String> others = home == null ? List.of() : p.homes().stream()
                .filter(h -> !h.name().equals(name) && h.usedBy().equals(home.usedBy()) && !h.drained())
                .map(h -> h.address() + (h.state().tone().equals("ok") ? "" : " (" + h.state().text() + ")"))
                .toList();
        boolean noneAnswers = !others.isEmpty() && others.stream().allMatch(o -> o.endsWith(")"));
        List<String> realmsOf = home == null ? List.of() : p.realms().stream()
                .filter(r -> home.usedBy().equals(r.realm().pool()))
                .map(Realms.RealmRow::name)
                .toList();
        String takeOver = others.isEmpty()
                ? " It is the last home server of server group " + (home == null ? "" : home.usedBy()) + " in service:"
                        + (realmsOf.isEmpty() ? " its logins" : " the logins of " + String.join(", ", realmsOf))
                        + " get no answer until it is resumed."
                : " The other home servers of server group " + home.usedBy() + " take them: " + String.join(", ", others) + "."
                        + (noneAnswers ? " None of them is known to answer: check them before you drain this one." : "");
        return pages.confirm("Drain " + address, "No new request goes to home server " + address + " on any RADIUS server until"
                + " it is resumed." + takeOver + " A login in the middle of EAP on it starts again. Its status checks go"
                + " on, so you see when it answers again.", "/realms/homes/" + name + "/drain",
                "Drain " + (home == null ? name : home.address()),
                RealmsPages.list(back, null), fields).data("warn", others.isEmpty() || noneAnswers);
    }

    /**
     * The pools defined with a virtual server of the database: those used only by such virtual servers with their own
     * authentication settings (any other is default's, from the file). From the pools as the servers report them: the
     * list of virtual servers carries no settings.
     */
    private java.util.Set<String> consolePools(Realms.Page p) {
        java.util.Set<String> owners = new java.util.HashSet<>();
        pages.poolOwners().forEach(v -> owners.add(v.name()));
        java.util.Set<String> out = new java.util.HashSet<>();
        p.pools().stream()
                .filter(o -> !o.virtualServers().isEmpty() && owners.containsAll(o.virtualServers()))
                .forEach(o -> out.add(o.name()));
        return out;
    }

    /** The line on top of the list: what there is, and what needs a look. */
    public record Status(int realms, int homes, int notAnswering, int drained, int pools, long inUse, long size,
            int nearlyFull, boolean usesKnown) {

        static Status of(List<Realms.RealmRow> realms, List<Realms.HomeRow> homes, List<Realms.PoolRow> pools) {
            int drained = (int) homes.stream().filter(Realms.HomeRow::drained).count();
            int answering = (int) homes.stream().filter(h -> !h.drained() && "ok".equals(h.state().tone())).count();
            long inUse = pools.stream().filter(p -> p.inUse() != null).mapToLong(Realms.PoolRow::inUse).sum();
            long size = pools.stream().filter(p -> p.inUse() != null).mapToLong(Realms.PoolRow::size).sum();
            int nearly = (int) pools.stream().filter(p -> p.inUse() != null && !"ok".equals(p.tone())).count();
            return new Status(realms.size(), homes.size(), homes.size() - drained - answering, drained, pools.size(),
                    inUse, size, nearly, pools.stream().anyMatch(p -> p.inUse() != null));
        }

        public String inUseText() {
            return io.radiusward.console.Numbers.grouped(inUse) + " of " + io.radiusward.console.Numbers.grouped(size);
        }
    }

    /**
     * Each RadSec home server of a realm the console made, by its address: the CA its certificate must chain to and
     * our client certificate, in words. The servers' report has neither.
     */
    private java.util.Map<String, String> tlsOf(Realms.RealmRow realm) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (String vs : realm.virtualServers()) {
            VirtualServers.VirtualServer v = pages.one(vs);
            RealmForm f = v == null ? null : RealmForm.of(vs, RealmForm.idOf(realm.name()), v.settings());
            if (f == null) {
                continue;
            }
            for (RealmForm.Home h : f.filled()) {
                if (h.tls()) {
                    out.put(h.address(), "RadSec · trusted CA " + (h.caName().isEmpty() ? "none" : h.caName())
                            + (h.certificateName().isEmpty() ? "" : " · our certificate " + h.certificateName()));
                }
            }
        }
        return out;
    }

    /** The virtual servers of the database on which {@code realm} is one the console made: Edit and Delete there. */
    private List<String> realmEditors(Realms.RealmRow realm) {
        List<String> out = new java.util.ArrayList<>();
        java.util.Set<String> db = new java.util.HashSet<>(pages.realmOwners());
        for (String vs : realm.virtualServers()) {
            if (db.contains(vs)) {
                VirtualServers.VirtualServer v = pages.one(vs);
                if (v != null && RealmForm.of(vs, RealmForm.idOf(realm.name()), v.settings()) != null) {
                    out.add(vs);
                }
            }
        }
        return out;
    }

    @GET
    public TemplateInstance list(@QueryParam("selected") String selected, @QueryParam("vs") String vs,
            @QueryParam("q") String q, @QueryParam("done") String done, @QueryParam("problem") String problem,
            @QueryParam("note") String note, @QueryParam("name") String name) {
        Realms.Page p = realms.page();
        String only = vs == null ? "" : vs;
        List<Realms.RealmRow> rows = p.realms().stream()
                .filter(r -> only.isEmpty() || r.virtualServers().contains(only)).toList();
        List<Realms.PoolRow> pools = p.pools().stream()
                .filter(r -> only.isEmpty() || r.virtualServers().contains(only)).toList();
        java.util.Set<String> usedHomes = new java.util.HashSet<>();
        rows.forEach(r -> r.homes().forEach(h -> usedHomes.add(h.name())));
        List<Realms.HomeRow> homes = p.homes().stream()
                .filter(h -> only.isEmpty() || usedHomes.contains(h.name())).toList();
        Realms.RealmRow chosen = selected == null ? null
                : p.realms().stream().filter(r -> r.key().equals(selected)).findFirst().orElse(null);
        Realms.PoolRow chosenPool = selected == null || chosen != null ? null
                : p.pools().stream().filter(r -> r.key().equals(selected)).findFirst().orElse(null);
        Realms.Leases leases = chosenPool == null || chosenPool.inUse() == null ? null
                : realms.leases(chosenPool.name(), q, chosenPool.virtualServers().getFirst());
        TreeSet<String> virtualServers = new TreeSet<>();
        VirtualServers.Reading all = servers.all();
        if (all.ok()) {
            all.servers().forEach(v -> virtualServers.add(v.name()));
        }
        List<String> decidingHere = virtualServers.stream().filter(v -> !p.proxying().contains(v)).toList();
        return page.data("p", p)
                .data("rows", rows)
                .data("homes", homes)
                .data("pools", pools)
                .data("chosen", chosen)
                .data("chosenPool", chosenPool)
                .data("leases", leases)
                .data("q", q == null ? "" : q)
                .data("qParam", q == null || q.isBlank() ? "" : "&q=" + URLEncoder.encode(q, StandardCharsets.UTF_8))
                .data("vs", only)
                .data("vsQuery", only.isEmpty() ? "" : "&vs=" + URLEncoder.encode(only, StandardCharsets.UTF_8))
                .data("virtualServers", List.copyOf(virtualServers))
                .data("proxying", p.proxying())
                .data("decidingHere", decidingHere)
                .data("poolSource", consolePools(p).stream()
                        .collect(java.util.stream.Collectors.toMap(n -> n, n -> "console")))
                .data("canAddPool", identity.hasRole(Roles.ADMIN) && !pages.poolOwners().isEmpty())
                .data("canAddRealm", identity.hasRole(Roles.ADMIN) && !pages.realmOwners().isEmpty())
                .data("realmEditors", chosen == null || !identity.hasRole(Roles.ADMIN) ? List.of() : realmEditors(chosen))
                .data("realmId", chosen == null ? "" : RealmForm.idOf(chosen.name()))
                .data("tlsOf", chosen == null ? java.util.Map.of() : tlsOf(chosen))
                .data("done", done == null ? null
                        : done.equals("disconnected") ? "Disconnect sent: " + (note == null ? "" : note) + "."
                        : doneText(done, name))
                .data("status", Status.of(rows, homes, pools))
                .data("canDisconnect", identity.hasRole(Roles.OPERATOR) && realms.canDisconnect())
                .data("problem", problem)
                .data("admin", identity.hasRole(Roles.ADMIN));
    }
}
