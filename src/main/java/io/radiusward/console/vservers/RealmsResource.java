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
import java.util.List;
import java.util.TreeSet;

/**
 * The Realms and pools page (the mockups realms.html, realms-pool.html, realms-vs.html; S13): proxy realms with where
 * they go and how they stand on every RADIUS server, their home servers, and the IP pools with how full they are; one
 * realm or pool opened beside the lists, a pool's leases found there. The configuration file's are read-only; an admin
 * adds a pool to a virtual server of the database that has its own authentication settings.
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
    @Location("realms")
    Template page;

    @Inject
    @Location("pool-form")
    Template poolForm;

    @Inject
    VirtualServerWrites writes;

    @Inject
    @Location("realm-form")
    Template realmForm;

    @Inject
    io.radiusward.console.operator.Operators operators;

    @Inject
    Certificates certificates;

    @Inject
    NasClients nasClients;

    @Inject
    ShownOnce held;

    @Inject
    @Location("pool-preview")
    Template poolPreview;

    @Inject
    @Location("disconnect-confirm")
    Template disconnectConfirm;

    @Inject
    @Location("realms-confirm")
    Template confirmPage;

    /** A field the confirm page sends with its form. */
    public record Hidden(String name, String value) {}

    /** A page that says what an action does and asks to confirm it: no browser dialog (every client answers it). */
    private TemplateInstance confirm(String title, String what, String action, String button, String cancel,
            List<Hidden> fields) {
        return confirmPage.data("title", title).data("what", what).data("action", action).data("button", button)
                .data("cancel", cancel).data("fields", fields).data("warn", false).data("password", false)
                .data("problem", null).data("needsCode", false).data("points", List.of());
    }

    /** A delete's page: what goes, point by point, and your password every time, as for a NAS client or certificate. */
    private TemplateInstance deletePage(String title, List<String> points, String action, String button, String cancel,
            List<Hidden> fields, String problem) {
        return confirm(title, "", action, button, cancel, fields).data("points", points).data("password", true)
                .data("problem", problem).data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    private static String list(String back, String selected) {
        String q = (selected == null ? "" : "selected=" + URLEncoder.encode(selected, StandardCharsets.UTF_8))
                + (back == null || back.isBlank() ? "" : (selected == null ? "" : "&") + "vs="
                        + URLEncoder.encode(back, StandardCharsets.UTF_8));
        return "/realms" + (q.isEmpty() ? "" : "?" + q);
    }

    @GET
    @Path("pools/{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public Object confirmDeletePool(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("vs") String vs,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return problem("Pool " + name + " is not one of " + vs + "'s settings: delete it where it is defined");
        }
        return deletePoolPage(v, name, back, null);
    }

    private TemplateInstance deletePoolPage(VirtualServers.VirtualServer v, String name, String back, String problem) {
        List<Hidden> fields = new java.util.ArrayList<>(List.of(new Hidden("vs", v.name())));
        if (back != null && !back.isBlank()) {
            fields.add(new Hidden("back", back));
        }
        Realms.PoolRow row = realms.page().pools().stream().filter(p -> p.name().equals(name)).findFirst().orElse(null);
        String use = row == null || row.inUse() == null ? null : io.radiusward.console.Numbers.grouped(row.inUse())
                + " of its " + io.radiusward.console.Numbers.grouped(row.size()) + " addresses are in use";
        List<String> points = new java.util.ArrayList<>();
        points.add("it goes from " + v.name() + "'s settings: users with Pool-Name := " + name
                + " get no address from it any more, within seconds");
        points.add(use == null ? "addresses in use stay with their sessions until those stop"
                : use + ": they stay with their sessions until those stop");
        points.add("its audit history stays");
        return deletePage("Delete pool " + name + "?", points, "/realms/pools/" + name + "/delete",
                "Delete pool " + name, list(back, "pool:" + name), fields, problem);
    }

    @GET
    @Path("delete")
    @RolesAllowed(Roles.ADMIN)
    public Object confirmDeleteRealm(@QueryParam("vs") String vs, @QueryParam("id") String id,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = one(vs);
        RealmForm before = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (before == null) {
            return problem("This realm is not one the console made on " + vs + ": delete it through the servers'"
                    + " write API (PUT /virtual-servers/" + vs + ")");
        }
        return deleteRealmPage(v, id, before, back, null);
    }

    private TemplateInstance deleteRealmPage(VirtualServers.VirtualServer v, String id, RealmForm before, String back,
            String problem) {
        List<Hidden> fields = new java.util.ArrayList<>(List.of(new Hidden("vs", v.name()), new Hidden("id", id)));
        if (back != null && !back.isBlank()) {
            fields.add(new Hidden("back", back));
        }
        List<String> points = new java.util.ArrayList<>();
        points.add("it goes from " + v.name() + "'s settings, with its home servers ("
                + String.join(", ", before.filled().stream().map(RealmForm.Home::address).toList())
                + ") and their secrets");
        boolean last = RealmForm.removed(v.settings(), v.name(), id).keySet().stream()
                .noneMatch(k -> k.startsWith("realm."));
        if (last) {
            List<String> defaults = realms.page().realms().stream()
                    .filter(r -> r.virtualServers().contains("default"))
                    .map(Realms.RealmRow::name)
                    .toList();
            points.add("it is " + v.name() + "'s only realm: " + v.name() + " goes back to default's realms"
                    + (defaults.isEmpty() ? ", and default has none, so every login is decided by its identity stores"
                            : " (" + String.join(", ", defaults) + "), and its other logins are decided by its"
                                    + " identity stores"));
        } else {
            points.add("logins of " + before.name() + " are decided by " + v.name() + "'s identity stores again");
        }
        points.add("its audit history stays");
        return deletePage("Delete realm " + before.name() + "?", points, "/realms/delete",
                "Delete realm " + before.name(), list(back, "realm:" + before.name()), fields, problem);
    }

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @jakarta.ws.rs.core.Context
    io.vertx.core.http.HttpServerRequest request;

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
        Realms.Done d = realms.drain(actor(), name, drain);
        String address = realms.page().homes().stream().filter(h -> h.name().equals(name)).findFirst()
                .map(Realms.HomeRow::address).orElse(name);
        return answer("/realms?" + filter(back) + "name=" + URLEncoder.encode(address, StandardCharsets.UTF_8) + "&",
                d, drain ? "drained" : "resumed");
    }

    /** {@code vs=<back>&} for a list filtered to a virtual server, else nothing. */
    private static String filter(String back) {
        return back == null || back.isBlank() ? "" : "vs=" + URLEncoder.encode(back, StandardCharsets.UTF_8) + "&";
    }

    @GET
    @Path("homes/{name}/drain")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance confirmDrain(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("back") String back) {
        List<Hidden> fields = back == null || back.isBlank() ? List.of() : List.of(new Hidden("back", back));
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
        return confirm("Drain " + address, "No new request goes to home server " + address + " on any RADIUS server until"
                + " it is resumed." + takeOver + " A login in the middle of EAP on it starts again. Its status checks go"
                + " on, so you see when it answers again.", "/realms/homes/" + name + "/drain",
                "Drain " + (home == null ? name : home.address()),
                list(back, null), fields).data("warn", others.isEmpty() || noneAnswers);
    }

    @GET
    @Path("pools/{name}/leases/{address}/release")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance confirmRelease(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @QueryParam("vs") String vs,
            @QueryParam("back") String back) {
        List<Hidden> fields = new java.util.ArrayList<>();
        if (vs != null && !vs.isBlank()) {
            fields.add(new Hidden("vs", vs));
        }
        if (back != null && !back.isBlank()) {
            fields.add(new Hidden("back", back));
        }
        return confirm("Release " + address, address + " was given with an Access-Accept whose session has not started."
                + " Released, the next login may get it; the device that held it gets it again first if it asks.",
                "/realms/pools/" + name + "/leases/" + address + "/release", "Release " + address,
                list(back, "pool:" + name), fields);
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/leases/{address}/release")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public jakarta.ws.rs.core.Response release(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @jakarta.ws.rs.FormParam("vs") String vs,
            @jakarta.ws.rs.FormParam("back") String back) {
        Realms.Done d = realms.release(actor(), name, address, vs == null || vs.isBlank() ? null : vs);
        return answer("/realms?selected=" + URLEncoder.encode("pool:" + name, StandardCharsets.UTF_8) + "&"
                + filter(back) + "name=" + URLEncoder.encode(address, StandardCharsets.UTF_8) + "&", d, "released");
    }

    private static jakarta.ws.rs.core.Response answer(String to, Realms.Done d, String done) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(to + (d.ok() ? "done=" + done
                : "problem=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)))).build();
    }

    /** The virtual servers a pool can be added to: of the database, with their own authentication settings. */
    private List<VirtualServers.VirtualServer> poolOwners() {
        VirtualServers.Reading all = servers.all();
        return !all.ok() ? List.of() : all.servers().stream()
                .filter(v -> v.fromDatabase() && v.ownAuthentication())
                .toList();
    }

    /**
     * The pools defined with a virtual server of the database: those used only by such virtual servers with their own
     * authentication settings (any other is default's, from the file). From the pools as the servers report them: the
     * list of virtual servers carries no settings.
     */
    private java.util.Set<String> consolePools(Realms.Page p) {
        java.util.Set<String> owners = new java.util.HashSet<>();
        poolOwners().forEach(v -> owners.add(v.name()));
        java.util.Set<String> out = new java.util.HashSet<>();
        p.pools().stream()
                .filter(o -> !o.virtualServers().isEmpty() && owners.containsAll(o.virtualServers()))
                .forEach(o -> out.add(o.name()));
        return out;
    }

    @GET
    @Path("pools/new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newPool(@QueryParam("vs") String vs) {
        String back = vs; // the list's filter, kept on the way back
        return poolForm(back, PoolForm.fresh(vs), java.util.Map.of(), null);
    }

    @jakarta.ws.rs.POST
    @Path("pools/new")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object addPool(@jakarta.ws.rs.FormParam("virtualServer") String virtualServer,
            @jakarta.ws.rs.FormParam("name") String name, @jakarta.ws.rs.FormParam("kind") String kind,
            @jakarta.ws.rs.FormParam("addresses") String addresses, @jakarta.ws.rs.FormParam("prefix") String prefix,
            @jakarta.ws.rs.FormParam("length") String length, @jakarta.ws.rs.FormParam("attribute") String attribute,
            @jakarta.ws.rs.FormParam("lease") String lease, @jakarta.ws.rs.FormParam("whenEmpty") String whenEmpty,
            @jakarta.ws.rs.FormParam("back") String back) {
        PoolForm form = new PoolForm(virtualServer, name, kind, addresses, prefix, length, attribute, lease, whenEmpty);
        VirtualServers.VirtualServer v = poolOwners().stream()
                .filter(o -> o.name().equals(form.virtualServer()))
                .findFirst()
                .orElse(null);
        java.util.Set<String> names = new java.util.HashSet<>();
        Realms.Page p = realms.page();
        p.pools().forEach(o -> names.add(o.name()));
        List<VirtualServerForm.Problem> problems = new java.util.ArrayList<>(form.check(names));
        if (v == null && !form.virtualServer().isEmpty()) {
            problems.add(new VirtualServerForm.Problem("virtualServer",
                    "not a virtual server of the database with its own authentication settings"));
        }
        if (problems.stream().noneMatch(x -> x.field().equals("addresses"))) {
            nasConflicts(form).stream().findFirst()
                    .ifPresent(c -> problems.add(new VirtualServerForm.Problem("addresses", c)));
        }
        if (!problems.isEmpty()) {
            return poolForm(back, form, byField(problems), null);
        }
        // the list carries no settings nor version: the virtual server read alone, as Edit does
        VirtualServers.Reading one = servers.one(v.name());
        if (!one.ok() || one.servers().isEmpty()) {
            return poolForm(back, form, java.util.Map.of(), one.problem() != null ? one.problem()
                    : v.name() + " cannot be read: look again, then add the pool");
        }
        VirtualServers.VirtualServer current = one.servers().getFirst();
        VirtualServerWrites.Outcome o =
                writes.addPool(actor(), current.name(), current.version(), current.settings(), form);
        if (o.ok()) {
            return notApplied(o) != null ? problem(notApplied(o))
                    : to("pool-added", "pool:" + form.name(), back);
        }
        List<VirtualServerForm.Problem> refused = o.bySetting().stream()
                .map(x -> new VirtualServerForm.Problem(PoolForm.fieldOf(x.field()), x.message()))
                .toList();
        return poolForm(back, form, byField(refused), o.conflict()
                ? v.name() + " was changed meanwhile: look again, then add the pool"
                : o.message());
    }

    /**
     * Where an IPv4 pool's addresses meet a NAS client's address or network, on any virtual server: a user could be
     * given the device's address. In words, the first address of each.
     */
    List<String> nasConflicts(PoolForm form) {
        if (form.ipv6()) {
            return List.of();
        }
        List<long[]> mine = PoolForm.ranges(form.addresses());
        List<String> out = new java.util.ArrayList<>();
        NasClients.Listing all = nasClients.of(null);
        for (NasClients.Entry e : all.entries()) {
            long[] r = PoolForm.range(e.address(), false);
            String at = r == null ? null : PoolForm.overlap(mine, List.of(r));
            if (at != null) {
                out.add(e.address().contains("/") || e.address().contains("-")
                        ? at + " is in the network of NAS client " + e.name() + " (" + e.address() + ", "
                                + e.virtualServer() + "): its devices could be given each other's addresses"
                        : at + " is the address of NAS client " + e.name() + " (" + e.virtualServer()
                                + "): a user could be given the device's address");
            }
        }
        return out;
    }

    /** Where an IPv4 pool's addresses meet another pool's: the servers refuse it; said here before saving. */
    static List<String> poolConflicts(PoolForm form, List<Realms.PoolRow> pools, String editing) {
        if (form.ipv6()) {
            return List.of();
        }
        List<long[]> mine = PoolForm.ranges(form.addresses());
        List<String> out = new java.util.ArrayList<>();
        for (Realms.PoolRow p : pools) {
            if (p.name().equals(editing) || p.ranges() == null) {
                continue;
            }
            String at = PoolForm.overlap(mine, PoolForm.ranges(String.join(",", p.ranges())));
            if (at != null) {
                out.add(at + " is in pool " + p.name() + " too: two pools would give it out twice");
            }
        }
        return out;
    }

    /** What a pool form gives, as it is typed: the side panel of the pool form. */
    public record Preview(String count, String span, String who, List<String> good, List<String> bad) {}

    Preview preview(PoolForm form, String editing) {
        List<String> good = new java.util.ArrayList<>();
        List<String> bad = new java.util.ArrayList<>();
        String count;
        String span = "";
        if (form.ipv6()) {
            long n = form.prefixes();
            if (form.prefix().isEmpty() || form.prefixLength() < 0) {
                count = form.prefix().isEmpty() ? "No prefix yet" : "Not readable yet: a prefix with its length";
            } else if (n < 0 || form.lengthProblem() != null) {
                count = "Prefixes of /" + form.length();
                if (form.length().matches("\\d{1,3}")) {
                    bad.add(form.lengthProblem() != null ? form.lengthProblem() : "a prefix length from 1 to 128");
                }
            } else {
                count = io.radiusward.console.Numbers.grouped(n) + (n == 1 ? " prefix" : " prefixes") + " of /"
                        + form.length();
                good.add("each inside " + form.prefix());
            }
            span = form.prefix().isEmpty() ? "" : "from " + form.prefix() + ", in " + form.attribute();
        } else {
            List<long[]> rs = PoolForm.ranges(form.addresses());
            boolean readable = !form.addresses().isEmpty() && java.util.Arrays.stream(form.addresses().split(","))
                    .allMatch(x -> PoolForm.range(x, true) != null);
            if (!readable) {
                count = form.addresses().isEmpty() ? "No addresses yet" : "Not readable yet";
            } else {
                long n = PoolForm.count(form.addresses());
                count = io.radiusward.console.Numbers.grouped(n) + (n == 1 ? " address" : " addresses");
                long first = rs.stream().mapToLong(r -> r[0]).min().orElse(0);
                long last = rs.stream().mapToLong(r -> r[1]).max().orElse(0);
                span = first == last ? PoolForm.text(first) : PoolForm.text(first) + " to " + PoolForm.text(last);
                if (n > 65_536) {
                    bad.add("more than 65,536 addresses: the servers refuse it");
                }
                List<String> pools = poolConflicts(form, realms.page().pools(), editing);
                List<String> nas = nasConflicts(form);
                bad.addAll(pools);
                bad.addAll(nas);
                if (pools.isEmpty()) {
                    good.add("no other pool has these addresses");
                }
                if (nas.isEmpty()) {
                    good.add("no NAS client has one of them");
                }
            }
        }
        String who = "for users with Pool-Name := " + (form.name().isEmpty() ? "…" : form.name())
                + (form.virtualServer().isEmpty() ? "" : " on " + form.virtualServer());
        return new Preview(count, span, who, good, bad);
    }

    @Inject
    @Location("realms-changes")
    Template changesPart;

    /** {@code changes} as the save bar lists them: each one changed, in the form's words. */
    static List<AuthChanges.Change> listed(java.util.Map<String, String> changes) {
        return changes.entrySet().stream().map(e -> new AuthChanges.Change(e.getValue().contains(" → ") ? "changed"
                : e.getValue().equals("removed") ? "removed" : "added", e.getKey() + ": " + e.getValue())).toList();
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/changes")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance poolChanges(@jakarta.ws.rs.PathParam("name") String name,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = one(f.getFirst("virtualServer"));
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return changesPart.data("changes", List.of());
        }
        PoolForm form = new PoolForm(v.name(), name, f.getFirst("kind"), f.getFirst("addresses"), f.getFirst("prefix"),
                f.getFirst("length"), f.getFirst("attribute"), f.getFirst("lease"), f.getFirst("whenEmpty"));
        return changesPart.data("changes", listed(PoolForm.changes(PoolForm.of(v.name(), name, v.settings()), form)));
    }

    @jakarta.ws.rs.POST
    @Path("changes")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance realmChanges(jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        String replacing = f.getFirst("replacing");
        VirtualServers.VirtualServer v = one(f.getFirst("virtualServer"));
        RealmForm before = v == null || replacing == null ? null : RealmForm.of(v.name(), replacing, v.settings());
        if (before == null) {
            return changesPart.data("changes", List.of());
        }
        List<RealmForm.Home> homes = new java.util.ArrayList<>();
        for (int i = 0; i < RealmForm.HOMES; i++) {
            homes.add(new RealmForm.Home(f.getFirst("home" + i + ".address"), f.getFirst("home" + i + ".transport"),
                    f.getFirst("home" + i + ".secret"), f.getFirst("home" + i + ".certificate"),
                    f.getFirst("home" + i + ".ca")));
        }
        RealmForm form = new RealmForm(v.name(), f.getFirst("name"), f.getFirst("type"), f.containsKey("strip"),
                f.containsKey("stripVlans"), f.getFirst("operatorName"), homes);
        return changesPart.data("changes", listed(form.changes(before,
                form.secrets(java.util.Set.copyOf(v.secretNames()), replacing))));
    }

    @jakarta.ws.rs.POST
    @Path("pools/preview")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance poolPreview(jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        String editing = f.getFirst("editing");
        PoolForm form = new PoolForm(f.getFirst("virtualServer"), editing != null && !editing.isBlank() ? editing
                : f.getFirst("name"), f.getFirst("kind"), f.getFirst("addresses"), f.getFirst("prefix"),
                f.getFirst("length"), f.getFirst("attribute"), f.getFirst("lease"), f.getFirst("whenEmpty"));
        return poolPreview.data("w", preview(form, editing));
    }

    /** Virtual server {@code name} read alone (with its version, settings and secret names); null when it cannot be. */
    private VirtualServers.VirtualServer one(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        VirtualServers.Reading r = servers.one(name);
        return r.ok() && !r.servers().isEmpty() && r.servers().getFirst().fromDatabase() ? r.servers().getFirst() : null;
    }

    private static jakarta.ws.rs.core.Response to(String done, String selected) {
        return to(done, selected, null);
    }

    /** Back to the list, with the virtual server it was filtered to ({@code back}) kept. */
    private static jakarta.ws.rs.core.Response to(String done, String selected, String back) {
        return to(done, selected, back, selected == null ? null : selected.substring(selected.indexOf(':') + 1));
    }

    private static jakarta.ws.rs.core.Response to(String done, String selected, String back, String name) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create("/realms?done=" + done
                + (name == null ? "" : "&name=" + URLEncoder.encode(name, StandardCharsets.UTF_8))
                + (selected == null ? "" : "&selected=" + URLEncoder.encode(selected, StandardCharsets.UTF_8))
                + (back == null || back.isBlank() ? "" : "&vs=" + URLEncoder.encode(back, StandardCharsets.UTF_8))))
                .build();
    }

    private static jakarta.ws.rs.core.Response problem(String message) {
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(
                "/realms?problem=" + URLEncoder.encode(message, StandardCharsets.UTF_8))).build();
    }

    /** What to say when the servers stored a write but did not apply it; {@code null} when they applied it. */
    private static String notApplied(VirtualServerWrites.Outcome o) {
        VirtualServerWrites.Written w = o.written();
        return w == null || w.applied() ? null
                : "Saved as version " + w.version() + " of " + w.name() + ", but the RADIUS servers did not apply it"
                        + (w.refused() == null ? "" : ": " + w.refused()) + ". Change it again, or undo it.";
    }

    private static jakarta.ws.rs.core.Response done(VirtualServerWrites.Outcome o, String done, String selected) {
        return done(o, done, selected, null);
    }

    private static jakarta.ws.rs.core.Response done(VirtualServerWrites.Outcome o, String done, String selected,
            String back) {
        String problem = notApplied(o);
        return problem != null ? problem(problem) : to(done, selected, back);
    }

    /** A delete done: back to the list without a selection, its name in the notice. */
    private static jakarta.ws.rs.core.Response gone(VirtualServerWrites.Outcome o, String done, String name,
            String back) {
        String problem = notApplied(o);
        return problem != null ? problem(problem) : to(done, null, back, name);
    }

    private static String refusal(VirtualServerWrites.Outcome o, String vs) {
        return o.conflict() ? vs + " was changed meanwhile: look again, then try once more" : o.message();
    }

    // ---- Disconnect: a lease's user's sessions ended on their NAS (ADR 0036) ----

    @GET
    @Path("pools/{name}/leases/{address}/disconnect")
    @RolesAllowed(Roles.OPERATOR)
    public TemplateInstance confirmDisconnect(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @QueryParam("user") String user,
            @QueryParam("vs") String vs) {
        return disconnectPage(name, address, user, vs, null);
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/leases/{address}/disconnect")
    @RolesAllowed(Roles.OPERATOR)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object disconnect(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @jakarta.ws.rs.FormParam("user") String user,
            @jakarta.ws.rs.FormParam("vs") String vs, @jakarta.ws.rs.FormParam("confirmPassword") String password,
            @jakarta.ws.rs.FormParam("code") String code) {
        if (user == null || user.isBlank() || vs == null || vs.isBlank()) {
            return problem("Which user, on which virtual server: open the lease again");
        }
        io.radiusward.console.operator.Operators.Actor actor = actor();
        if (!actor.stepUpFresh(java.time.Instant.now())) { // it ends someone's sessions: your password again
            if (password == null || password.isEmpty() || !operators.confirm(actor, password, code)) {
                return disconnectPage(name, address, user, vs,
                        password == null || password.isEmpty() ? null : "That password or code is not right.");
            }
            actor = new io.radiusward.console.operator.Operators.Actor(actor.name(), actor.sessionHash(),
                    actor.address(), java.time.Instant.now());
        }
        Realms.Done d = realms.disconnect(actor, user, vs);
        String back = "/realms?selected=" + URLEncoder.encode("pool:" + name, StandardCharsets.UTF_8) + "&";
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(back + (d.ok()
                ? "done=disconnected&note=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)
                : "problem=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)))).build();
    }

    private TemplateInstance disconnectPage(String pool, String address, String user, String vs, String problem) {
        io.radiusward.console.operator.Operators.Actor actor = actor();
        return disconnectConfirm.data("pool", pool)
                .data("address", address)
                .data("user", user == null ? "" : user)
                .data("vs", vs == null ? "" : vs)
                .data("problem", problem)
                .data("canDisconnect", realms.canDisconnect())
                .data("stepUp", !actor.stepUpFresh(java.time.Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    // ---- a pool of a database virtual server: edited, deleted (ADR 0079) ----

    @GET
    @Path("pools/{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    public Object editPool(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("vs") String vs,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return problem("Pool " + name + " is not one of " + vs + "'s settings: change it where it is defined");
        }
        PoolForm form = PoolForm.of(v.name(), name, v.settings());
        return poolForm(back, form, java.util.Map.of(), null).data("editing", name).data("w", preview(form, name));
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object changePool(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.FormParam("virtualServer") String virtualServer, @jakarta.ws.rs.FormParam("kind") String kind,
            @jakarta.ws.rs.FormParam("addresses") String addresses, @jakarta.ws.rs.FormParam("prefix") String prefix,
            @jakarta.ws.rs.FormParam("length") String length, @jakarta.ws.rs.FormParam("attribute") String attribute,
            @jakarta.ws.rs.FormParam("lease") String lease, @jakarta.ws.rs.FormParam("whenEmpty") String whenEmpty,
            @jakarta.ws.rs.FormParam("back") String back) {
        PoolForm form = new PoolForm(virtualServer, name, kind, addresses, prefix, length, attribute, lease, whenEmpty);
        VirtualServers.VirtualServer v = one(form.virtualServer());
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return problem("Pool " + name + " is not one of " + virtualServer + "'s settings any more");
        }
        List<VirtualServerForm.Problem> problems = new java.util.ArrayList<>(form.check(java.util.Set.of()).stream()
                .filter(x -> !x.field().equals("name"))
                .toList());
        if (problems.stream().noneMatch(x -> x.field().equals("addresses"))) {
            nasConflicts(form).stream().findFirst()
                    .ifPresent(c -> problems.add(new VirtualServerForm.Problem("addresses", c)));
        }
        if (!problems.isEmpty()) {
            return poolForm(back, form, byField(problems), null).data("editing", name).data("w", preview(form, name));
        }
        PoolForm was = PoolForm.of(v.name(), name, v.settings());
        java.util.Map<String, String> details = PoolForm.changes(was, form);
        if (details.isEmpty()) { // nothing to save: no write, no audit line
            return to("pool-unchanged", "pool:" + name, back);
        }
        java.util.Map<String, String> after = form.replacing(v.settings());
        VirtualServerWrites.Outcome o = writes.write(actor(), v.name(), v.version(), v.settings(), after,
                java.util.Map.of(), io.radiusward.console.audit.AuditEntry.Kind.CHANGE,
                "Changed IP pool " + name + " of virtual server " + v.name() + " (" + form.summary() + ")",
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "IP pool", name, details));
        if (o.ok()) {
            return done(o, "pool-changed", "pool:" + name, back);
        }
        List<VirtualServerForm.Problem> refused = o.bySetting().stream()
                .map(x -> new VirtualServerForm.Problem(PoolForm.fieldOf(x.field()), x.message()))
                .toList();
        return poolForm(back, form, byField(refused), refusal(o, v.name())).data("editing", name)
                .data("w", preview(form, name));
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object deletePool(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.FormParam("vs") String vs, @jakarta.ws.rs.FormParam("back") String back,
            @jakarta.ws.rs.FormParam("password") String password, @jakarta.ws.rs.FormParam("code") String code) {
        VirtualServers.VirtualServer v = one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return problem("Pool " + name + " is not one of " + vs + "'s settings: delete it where it is defined");
        }
        if (!operators.confirm(actor(), password == null ? "" : password, code, "delete IP pool " + name
                + " of virtual server " + v.name())) {
            return deletePoolPage(v, name, back, "That password or code is not right.");
        }
        PoolForm was = PoolForm.of(v.name(), name, v.settings());
        VirtualServerWrites.Outcome o = writes.write(actor(), v.name(), v.version(), v.settings(),
                PoolForm.removed(v.settings(), name), java.util.Map.of(),
                io.radiusward.console.audit.AuditEntry.Kind.DELETE,
                "Deleted IP pool " + name + " of virtual server " + v.name(),
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "IP pool", name,
                        java.util.Map.of("gave", was.gives())));
        return o.ok() ? gone(o, "pool-deleted", name, back) : problem(refusal(o, v.name()));
    }

    // ---- a realm of a database virtual server, with its server group and home servers (ADR 0078) ----

    /** The virtual servers a realm can be added to: those of the database. */
    private List<String> realmOwners() {
        VirtualServers.Reading all = servers.all();
        return !all.ok() ? List.of() : all.servers().stream()
                .filter(VirtualServers.VirtualServer::fromDatabase)
                .map(VirtualServers.VirtualServer::name)
                .toList();
    }

    /** The realm names {@code v}'s own settings name. */
    private static java.util.Set<String> realmNames(VirtualServers.VirtualServer v) {
        java.util.Set<String> out = new java.util.HashSet<>();
        v.settings().forEach((k, val) -> {
            if (k.matches("realm\\.[^.]+\\.name")) {
                out.add(val.trim().toLowerCase(java.util.Locale.ROOT));
            }
        });
        return out;
    }

    /** Whether {@code v} has proxy settings of its own (and so does not use default's realms). */
    private static boolean ownProxy(VirtualServers.VirtualServer v) {
        return v.settings().keySet().stream().anyMatch(k -> k.startsWith("proxy.") || k.startsWith("realm.")
                || k.startsWith("pool.") || k.startsWith("home."));
    }

    @GET
    @Path("new")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance newRealm(@QueryParam("vs") String vs) {
        String back = vs;
        return realmForm(back, RealmForm.fresh(vs == null ? "" : vs), null, java.util.Map.of(), null, false);
    }

    @GET
    @Path("edit")
    @RolesAllowed(Roles.ADMIN)
    public Object editRealm(@QueryParam("vs") String vs, @QueryParam("id") String id,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = one(vs);
        RealmForm form = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (form == null) {
            return problem("This realm is not one the console made on " + vs + ": change it through the servers' write API (PUT /virtual-servers/" + vs + ")");
        }
        return realmForm(back, form, id, java.util.Map.of(), null, false);
    }

    @jakarta.ws.rs.POST
    @Path("{action:new|edit}")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object saveRealm(@jakarta.ws.rs.PathParam("action") String action,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        String replacing = action.equals("edit") ? f.getFirst("replacing") : null;
        String back = f.getFirst("back");
        // the secrets typed before a refused save, held for this step rather than sent back into the page
        String session = actor().sessionHash();
        java.util.Map<String, String> typed = held.take(session, heldKey(f.getFirst("virtualServer"),
                f.getFirst("name")), java.time.Instant.now());
        List<RealmForm.Home> homes = new java.util.ArrayList<>();
        for (int i = 0; i < RealmForm.HOMES; i++) {
            String secret = f.getFirst("home" + i + ".secret");
            if ((secret == null || secret.isEmpty()) && typed.containsKey("home" + i)) {
                secret = typed.get("home" + i);
            }
            homes.add(new RealmForm.Home(f.getFirst("home" + i + ".address"), f.getFirst("home" + i + ".transport"),
                    secret, f.getFirst("home" + i + ".certificate"), f.getFirst("home" + i + ".ca")));
        }
        RealmForm form = new RealmForm(f.getFirst("virtualServer"), f.getFirst("name"), f.getFirst("type"),
                f.containsKey("strip"), f.containsKey("stripVlans"), f.getFirst("operatorName"), homes);
        VirtualServers.VirtualServer v = one(form.virtualServer());
        if (v == null) { // every other problem said in the same round
            List<VirtualServerForm.Problem> all = new java.util.ArrayList<>(form.check(java.util.Set.of(),
                    java.util.Set.of()));
            all.addAll(unresolved(form));
            if (!form.virtualServer().isEmpty()) {
                all.add(0, new VirtualServerForm.Problem("virtualServer", "not a virtual server of the database"));
            }
            return realmForm(back, form, replacing, byField(all), null, false);
        }
        RealmForm before = replacing == null ? null : RealmForm.of(v.name(), replacing, v.settings());
        if (replacing != null && before == null) {
            return problem("This realm is not one the console made on " + v.name() + " any more");
        }
        java.util.Set<String> taken = realmNames(v);
        if (before != null) {
            taken.remove(before.name());
        }
        java.util.Set<String> secrets = java.util.Set.copyOf(v.secretNames());
        // a secret kept only when the home server keeps its name: the same realm id
        java.util.Set<String> kept = before != null && before.id().equals(form.id()) ? secrets : java.util.Set.of();
        List<VirtualServerForm.Problem> problems = new java.util.ArrayList<>(form.check(taken, kept));
        if (!problems.isEmpty()) {
            // the servers say "unknown host" only once everything else is right: said here in the same round
            problems.addAll(unresolved(form));
            return realmForm(back, form, replacing, byField(problems), null, false);
        }
        io.radiusward.console.operator.Operators.Actor actor = actor();
        // a realm decides who may log in (its home servers do): your password, as on "Who may log in"
        if (!actor.stepUpFresh(java.time.Instant.now())) {
            String password = f.getFirst("confirmPassword");
            if (password == null || password.isEmpty()) {
                return realmForm(back, form, replacing, java.util.Map.of(), null, true);
            }
            if (!operators.confirm(actor, password, f.getFirst("code"), (before == null ? "add realm " : "change realm ")
                    + form.name() + " of virtual server " + v.name())) {
                return realmForm(back, form, replacing,
                        java.util.Map.of("confirmPassword", "That password or code is not right."), null, true);
            }
            actor = new io.radiusward.console.operator.Operators.Actor(actor.name(), actor.sessionHash(),
                    actor.address(), java.time.Instant.now());
        }
        java.util.Map<String, String> after = form.settings(v.settings(), replacing);
        java.util.Map<String, String> secretChanges = form.secrets(secrets, replacing);
        java.util.Map<String, String> details = form.changes(before, secretChanges);
        if (before != null && details.isEmpty() && after.equals(new java.util.TreeMap<>(v.settings()))) {
            return to("realm-unchanged", "realm:" + form.name(), back);
        }
        VirtualServerWrites.Outcome o = writes.write(actor, v.name(), v.version(), v.settings(), after, secretChanges,
                io.radiusward.console.audit.AuditEntry.Kind.SECURITY, // who may log in, as on "Who may log in"
                (before == null ? "Added realm " : "Changed realm ") + form.summary() + " of virtual server "
                        + v.name(), new VirtualServerWrites.Filed(Realms.AREA_POOLS, "realm", form.name(), details));
        if (o.ok()) {
            return done(o, before == null ? "realm-added" : "realm-changed", "realm:" + form.name(), back);
        }
        List<VirtualServerForm.Problem> refused = o.bySetting().stream()
                .map(x -> new VirtualServerForm.Problem(RealmForm.fieldOf(x.field()), x.message()))
                .toList();
        return realmForm(back, form, replacing, byField(refused), refusal(o, v.name()), false);
    }

    @jakarta.ws.rs.POST
    @Path("delete")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object deleteRealm(@jakarta.ws.rs.FormParam("vs") String vs,
            @jakarta.ws.rs.FormParam("id") String id, @jakarta.ws.rs.FormParam("back") String back,
            @jakarta.ws.rs.FormParam("password") String password, @jakarta.ws.rs.FormParam("code") String code) {
        VirtualServers.VirtualServer v = one(vs);
        RealmForm before = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (before == null) {
            return problem("This realm is not one the console made on " + vs + ": delete it through the servers' write API (PUT /virtual-servers/" + vs + ")");
        }
        if (!operators.confirm(actor(), password == null ? "" : password, code, "delete realm " + before.name()
                + " of virtual server " + v.name())) {
            return deleteRealmPage(v, id, before, back, "That password or code is not right.");
        }
        java.util.Map<String, String> after = RealmForm.removed(v.settings(), v.name(), id);
        java.util.Map<String, String> secretChanges = new java.util.TreeMap<>();
        String prefix = "home." + RealmForm.idOf(v.name()) + "-" + id + "-";
        v.secretNames().stream().filter(k -> k.startsWith(prefix)).forEach(k -> secretChanges.put(k, null));
        VirtualServerWrites.Outcome o = writes.write(actor(), v.name(), v.version(), v.settings(), after,
                secretChanges, io.radiusward.console.audit.AuditEntry.Kind.DELETE,
                "Deleted realm " + before.name() + " of virtual server " + v.name(),
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "realm", before.name(),
                        java.util.Map.of("home servers", String.join(", ", before.filled().stream()
                                .map(RealmForm.Home::address).toList()), "their secrets", "removed")));
        return o.ok() ? gone(o, "realm-deleted", before.name(), back) : problem(refusal(o, v.name()));
    }

    /** Where the secrets typed into one realm's form wait for its next step: only that realm's form takes them. */
    static String heldKey(String virtualServer, String realm) {
        return "realm-secrets/" + (virtualServer == null ? "" : virtualServer.strip()) + "/"
                + (realm == null ? "" : realm.strip().toLowerCase(java.util.Locale.ROOT));
    }

    /** The home servers whose host does not resolve here: the servers would refuse them on the next round. */
    static List<VirtualServerForm.Problem> unresolved(RealmForm form) {
        List<VirtualServerForm.Problem> out = new java.util.ArrayList<>();
        for (int i = 0; i < form.homes().size(); i++) {
            String a = form.homes().get(i).address();
            if (a.isEmpty() || !RealmForm.HOST.matcher(a).matches()) {
                continue;
            }
            String host = form.homes().get(i).host();
            if (host.matches("[0-9.]+") || host.contains(":")) {
                continue; // an address: nothing to resolve
            }
            try {
                java.net.InetAddress.getByName(host);
            } catch (java.net.UnknownHostException e) {
                out.add(new VirtualServerForm.Problem("home" + i, "unknown host " + host
                        + ": its name must resolve on the RADIUS servers"));
            }
        }
        return out;
    }

    private TemplateInstance realmForm(String back, RealmForm form, String replacing, java.util.Map<String, String> problems,
            String message, boolean stepUp) {
        java.util.Map<String, String> typed = new java.util.LinkedHashMap<>();
        for (int i = 0; i < form.homes().size(); i++) {
            if (!form.homes().get(i).secret().isEmpty()) {
                typed.put("home" + i, form.homes().get(i).secret());
            }
        }
        if (!typed.isEmpty()) {
            held.keep(actor().sessionHash(), heldKey(form.virtualServer(), form.name()), typed, java.time.Instant.now());
        }
        form = form.withoutSecrets(); // never sent back into the page
        VirtualServers.VirtualServer v = one(form.virtualServer());
        List<String> serverCerts = new java.util.ArrayList<>();
        List<String> cas = new java.util.ArrayList<>();
        Certificates.Page c = certificates.page();
        if (c.ok()) {
            c.certificates().stream().filter(r -> r.stored() != null).forEach(r -> serverCerts.add(r.stored().name()));
            c.cas().stream().filter(r -> r.stored() != null).forEach(r -> cas.add(r.stored().name()));
        }
        List<HomeRow> homeRows = new java.util.ArrayList<>();
        java.util.Set<String> stored = v == null ? java.util.Set.of() : java.util.Set.copyOf(v.secretNames());
        for (int i = 0; i < form.homes().size(); i++) {
            String k = "home" + i;
            boolean storedSecret = replacing != null && replacing.equals(form.id())
                    && stored.contains("home." + RealmForm.homeId(form.virtualServer(), form.id(), i + 1) + ".secret");
            homeRows.add(new HomeRow(form.homes().get(i), i, problems.get(k), problems.get(k + ".secret"),
                    problems.get(k + ".ca"), problems.get(k + ".certificate"),
                    typed.containsKey(k) ? "typed" : storedSecret ? "stored" : ""));
        }
        return realmForm.data("f", form)
                .data("noChanges", List.of())
                .data("back", back == null || back.isBlank() ? null : back)
                .data("homeRows", homeRows)
                .data("replacing", replacing)
                .data("owners", realmOwners())
                .data("takesOverDefault", v != null && !ownProxy(v))
                .data("problems", problems)
                .data("message", message)
                .data("stepUp", stepUp)
                .data("needsCode", stepUp && operators.needsCode(identity.getPrincipal().getName()))
                .data("certificates", serverCerts)
                .data("cas", cas)
                .data("vlanAttributes", RealmForm.VLAN_ATTRIBUTES);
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

    /** A home server of the realm form with what the console or the servers said of each of its fields. */
    public record HomeRow(RealmForm.Home h, int index, String address, String secret, String ca, String certificate,
            String kept) {

        /** Its place counted from 1, for the example under its address. */
        public int number() {
            return index + 1;
        }
    }

    /**
     * Each RadSec home server of a realm the console made, by its address: the CA its certificate must chain to and
     * our client certificate, in words. The servers' report has neither.
     */
    private java.util.Map<String, String> tlsOf(Realms.RealmRow realm) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        for (String vs : realm.virtualServers()) {
            VirtualServers.VirtualServer v = one(vs);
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
        java.util.Set<String> db = new java.util.HashSet<>(realmOwners());
        for (String vs : realm.virtualServers()) {
            if (db.contains(vs)) {
                VirtualServers.VirtualServer v = one(vs);
                if (v != null && RealmForm.of(vs, RealmForm.idOf(realm.name()), v.settings()) != null) {
                    out.add(vs);
                }
            }
        }
        return out;
    }

    private static java.util.Map<String, String> byField(List<VirtualServerForm.Problem> problems) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        problems.forEach(p -> out.merge(p.field(), p.message(), (a, b) -> a + " " + b));
        return out;
    }

    private TemplateInstance poolForm(String back, PoolForm form, java.util.Map<String, String> problems, String message) {
        return poolForm.data("f", form)
                .data("noChanges", List.of())
                .data("w", preview(form, null))
                .data("back", back == null || back.isBlank() ? null : back)
                .data("editing", null)
                .data("owners", poolOwners().stream().map(VirtualServers.VirtualServer::name).toList())
                .data("attributes", PoolForm.IPV6_ATTRIBUTES)
                .data("problems", problems)
                .data("message", message);
    }

    private io.radiusward.console.operator.Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new io.radiusward.console.operator.Operators.Actor(identity.getPrincipal().getName(),
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.SESSION), address,
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.STEP_UP_AT));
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
                .data("vs", only)
                .data("vsQuery", only.isEmpty() ? "" : "&vs=" + URLEncoder.encode(only, StandardCharsets.UTF_8))
                .data("virtualServers", List.copyOf(virtualServers))
                .data("proxying", p.proxying())
                .data("decidingHere", decidingHere)
                .data("poolSource", consolePools(p).stream()
                        .collect(java.util.stream.Collectors.toMap(n -> n, n -> "console")))
                .data("canAddPool", identity.hasRole(Roles.ADMIN) && !poolOwners().isEmpty())
                .data("canAddRealm", identity.hasRole(Roles.ADMIN) && !realmOwners().isEmpty())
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
