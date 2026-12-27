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

/**
 * The IP pools of the database's virtual servers with their own authentication settings (ADR 0079): added, edited,
 * deleted; and a pool's leases, released or their user disconnected (ADR 0036).
 */
@Path("/realms")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class PoolsResource {

    @Inject
    Realms realms;

    @Inject
    VirtualServers servers;

    @Inject
    VirtualServerWrites writes;

    @Inject
    Acting acting;

    @Inject
    NasClients nasClients;

    @Inject
    RealmsPages pages;

    @Inject
    @Location("realms-changes")
    Template changesPart;

    @Inject
    @Location("pool-form")
    Template poolForm;

    @Inject
    @Location("pool-preview")
    Template poolPreview;

    @Inject
    @Location("disconnect-confirm")
    Template disconnectConfirm;

    @GET
    @Path("pools/{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    public Object confirmDeletePool(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("vs") String vs,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = pages.one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return RealmsPages.problem("Pool " + name + " is not one of " + vs + "'s settings: delete it where it is defined");
        }
        return deletePoolPage(v, name, back, null);
    }

    private TemplateInstance deletePoolPage(VirtualServers.VirtualServer v, String name, String back, String problem) {
        List<RealmsPages.Hidden> fields = new java.util.ArrayList<>(List.of(new RealmsPages.Hidden("vs", v.name())));
        if (back != null && !back.isBlank()) {
            fields.add(new RealmsPages.Hidden("back", back));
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
        return pages.deletePage("Delete pool " + name + "?", points, "/realms/pools/" + name + "/delete",
                "Delete pool " + name, RealmsPages.list(back, "pool:" + name), fields, problem);
    }

    @GET
    @Path("pools/{name}/leases/{address}/release")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance confirmRelease(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @QueryParam("vs") String vs,
            @QueryParam("back") String back, @QueryParam("q") String q) {
        List<RealmsPages.Hidden> fields = new java.util.ArrayList<>();
        if (q != null && !q.isBlank()) {
            fields.add(new RealmsPages.Hidden("q", q));
        }
        if (vs != null && !vs.isBlank()) {
            fields.add(new RealmsPages.Hidden("vs", vs));
        }
        if (back != null && !back.isBlank()) {
            fields.add(new RealmsPages.Hidden("back", back));
        }
        return pages.confirm("Release " + address, address + " was given with an Access-Accept whose session has not started."
                + " Released, the next login may get it; the device that held it gets it again first if it asks.",
                "/realms/pools/" + name + "/leases/" + address + "/release", "Release " + address,
                RealmsPages.leases(back, name, q), fields);
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/leases/{address}/release")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public jakarta.ws.rs.core.Response release(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.PathParam("address") String address, @jakarta.ws.rs.FormParam("vs") String vs,
            @jakarta.ws.rs.FormParam("back") String back, @jakarta.ws.rs.FormParam("q") String q) {
        Realms.Done d = realms.release(acting.actor(), name, address, vs == null || vs.isBlank() ? null : vs);
        return RealmsPages.answer("/realms?selected=" + URLEncoder.encode("pool:" + name, StandardCharsets.UTF_8) + "&"
                + RealmsPages.filter(back) + (q == null || q.isBlank() ? "" : "q=" + URLEncoder.encode(q, StandardCharsets.UTF_8) + "&")
                + "name=" + URLEncoder.encode(address, StandardCharsets.UTF_8) + "&", d, "released");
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
        VirtualServers.VirtualServer v = pages.poolOwners().stream()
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
            return poolForm(back, form, RealmsPages.byField(problems), null);
        }
        // the list carries no settings nor version: the virtual server read alone, as Edit does
        VirtualServers.Reading one = servers.one(v.name());
        if (!one.ok() || one.servers().isEmpty()) {
            return poolForm(back, form, java.util.Map.of(), one.problem() != null ? one.problem()
                    : v.name() + " cannot be read: look again, then add the pool");
        }
        VirtualServers.VirtualServer current = one.servers().getFirst();
        VirtualServerWrites.Outcome o =
                writes.addPool(acting.actor(), current.name(), current.version(), current.settings(), form);
        if (o.ok()) {
            return RealmsPages.notApplied(o) != null ? RealmsPages.problem(RealmsPages.notApplied(o))
                    : RealmsPages.to("pool-added", "pool:" + form.name(), back);
        }
        List<VirtualServerForm.Problem> refused = o.bySetting().stream()
                .map(x -> new VirtualServerForm.Problem(PoolForm.fieldOf(x.field()), x.message()))
                .toList();
        return poolForm(back, form, RealmsPages.byField(refused), o.conflict()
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

    @jakarta.ws.rs.POST
    @Path("pools/{name}/changes")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance poolChanges(@jakarta.ws.rs.PathParam("name") String name,
            jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        VirtualServers.VirtualServer v = pages.one(f.getFirst("virtualServer"));
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return changesPart.data("changes", List.of());
        }
        PoolForm form = new PoolForm(v.name(), name, f.getFirst("kind"), f.getFirst("addresses"), f.getFirst("prefix"),
                f.getFirst("length"), f.getFirst("attribute"), f.getFirst("lease"), f.getFirst("whenEmpty"));
        return changesPart.data("changes", RealmsPages.listed(PoolForm.changes(PoolForm.of(v.name(), name, v.settings()), form)));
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
            return RealmsPages.problem("Which user, on which virtual server: open the lease again");
        }
        // it ends someone's sessions: your password again
        Acting.Confirmation you = acting.confirmUnlessRecent(password, code, "disconnect " + user + " on virtual server " + vs);
        if (!you.ok()) {
            return disconnectPage(name, address, user, vs, you.problem());
        }
        Realms.Done d = realms.disconnect(you.actor(), user, vs);
        String back = "/realms?selected=" + URLEncoder.encode("pool:" + name, StandardCharsets.UTF_8) + "&";
        return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(back + (d.ok()
                ? "done=disconnected&note=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)
                : "problem=" + URLEncoder.encode(d.message(), StandardCharsets.UTF_8)))).build();
    }

    private TemplateInstance disconnectPage(String pool, String address, String user, String vs, String problem) {
        io.radiusward.console.operator.Operators.Actor actor = acting.actor();
        return disconnectConfirm.data("pool", pool)
                .data("address", address)
                .data("user", user == null ? "" : user)
                .data("vs", vs == null ? "" : vs)
                .data("problem", problem)
                .data("canDisconnect", realms.canDisconnect())
                .data("stepUp", !actor.stepUpFresh(java.time.Instant.now()))
                .data("needsCode", acting.needsCode());
    }

    @GET
    @Path("pools/{name}/edit")
    @RolesAllowed(Roles.ADMIN)
    public Object editPool(@jakarta.ws.rs.PathParam("name") String name, @QueryParam("vs") String vs,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = pages.one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return RealmsPages.problem("Pool " + name + " is not one of " + vs + "'s settings: change it where it is defined");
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
        VirtualServers.VirtualServer v = pages.one(form.virtualServer());
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return RealmsPages.problem("Pool " + name + " is not one of " + virtualServer + "'s settings any more");
        }
        List<VirtualServerForm.Problem> problems = new java.util.ArrayList<>(form.check(java.util.Set.of()).stream()
                .filter(x -> !x.field().equals("name"))
                .toList());
        if (problems.stream().noneMatch(x -> x.field().equals("addresses"))) {
            nasConflicts(form).stream().findFirst()
                    .ifPresent(c -> problems.add(new VirtualServerForm.Problem("addresses", c)));
        }
        if (!problems.isEmpty()) {
            return poolForm(back, form, RealmsPages.byField(problems), null).data("editing", name).data("w", preview(form, name));
        }
        PoolForm was = PoolForm.of(v.name(), name, v.settings());
        java.util.Map<String, String> details = PoolForm.changes(was, form);
        if (details.isEmpty()) { // nothing to save: no write, no audit line
            return RealmsPages.to("pool-unchanged", "pool:" + name, back);
        }
        java.util.Map<String, String> after = form.replacing(v.settings());
        VirtualServerWrites.Outcome o = writes.write(acting.actor(), v.name(), v.version(), v.settings(), after,
                java.util.Map.of(), io.radiusward.console.audit.AuditEntry.Kind.CHANGE,
                "Changed IP pool " + name + " of virtual server " + v.name() + " (" + form.summary() + ")",
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "IP pool", name, details));
        if (o.ok()) {
            return RealmsPages.done(o, "pool-changed", "pool:" + name, back);
        }
        List<VirtualServerForm.Problem> refused = o.bySetting().stream()
                .map(x -> new VirtualServerForm.Problem(PoolForm.fieldOf(x.field()), x.message()))
                .toList();
        return poolForm(back, form, RealmsPages.byField(refused), RealmsPages.refusal(o, v.name())).data("editing", name)
                .data("w", preview(form, name));
    }

    @jakarta.ws.rs.POST
    @Path("pools/{name}/delete")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object deletePool(@jakarta.ws.rs.PathParam("name") String name,
            @jakarta.ws.rs.FormParam("vs") String vs, @jakarta.ws.rs.FormParam("back") String back,
            @jakarta.ws.rs.FormParam("password") String password, @jakarta.ws.rs.FormParam("code") String code) {
        VirtualServers.VirtualServer v = pages.one(vs);
        if (v == null || !PoolForm.named(v.settings(), name)) {
            return RealmsPages.problem("Pool " + name + " is not one of " + vs + "'s settings: delete it where it is defined");
        }
        Acting.Confirmation you = acting.confirm(password, code, "delete IP pool " + name + " of virtual server " + v.name());
        if (!you.ok()) {
            return deletePoolPage(v, name, back, you.problemOr(Acting.TYPE_IT));
        }
        PoolForm was = PoolForm.of(v.name(), name, v.settings());
        VirtualServerWrites.Outcome o = writes.write(acting.actor(), v.name(), v.version(), v.settings(),
                PoolForm.removed(v.settings(), name), java.util.Map.of(),
                io.radiusward.console.audit.AuditEntry.Kind.DELETE,
                "Deleted IP pool " + name + " of virtual server " + v.name(),
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "IP pool", name,
                        java.util.Map.of("gave", was.gives())));
        return o.ok() ? RealmsPages.gone(o, "pool-deleted", name, back) : RealmsPages.problem(RealmsPages.refusal(o, v.name()));
    }

    private TemplateInstance poolForm(String back, PoolForm form, java.util.Map<String, String> problems, String message) {
        return poolForm.data("f", form)
                .data("noChanges", List.of())
                .data("w", preview(form, null))
                .data("back", back == null || back.isBlank() ? null : back)
                .data("editing", null)
                .data("owners", pages.poolOwners().stream().map(VirtualServers.VirtualServer::name).toList())
                .data("attributes", PoolForm.IPV6_ATTRIBUTES)
                .data("problems", problems)
                .data("message", message);
    }
}
