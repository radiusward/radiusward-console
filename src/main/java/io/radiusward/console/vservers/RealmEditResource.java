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
import java.util.List;

/** A realm of a database virtual server, with its server group and home servers (ADR 0078): added, edited, deleted. */
@Path("/realms")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class RealmEditResource {

    @Inject
    Realms realms;

    @Inject
    VirtualServerWrites writes;

    @Inject
    Acting acting;

    @Inject
    Certificates certificates;

    @Inject
    ShownOnce held;

    @Inject
    RealmsPages pages;

    @Inject
    @Location("realms-changes")
    Template changesPart;

    @Inject
    @Location("realm-form")
    Template realmForm;

    @GET
    @Path("delete")
    @RolesAllowed(Roles.ADMIN)
    public Object confirmDeleteRealm(@QueryParam("vs") String vs, @QueryParam("id") String id,
            @QueryParam("back") String back) {
        VirtualServers.VirtualServer v = pages.one(vs);
        RealmForm before = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (before == null) {
            return RealmsPages.problem(pages.why(vs, "This realm is not one the console made on " + vs + ": delete it through the servers'"
                    + " write API (PUT /virtual-servers/" + vs + ")"));
        }
        return deleteRealmPage(v, id, before, back, null);
    }

    private TemplateInstance deleteRealmPage(VirtualServers.VirtualServer v, String id, RealmForm before, String back,
            String problem) {
        List<RealmsPages.Hidden> fields = new java.util.ArrayList<>(List.of(new RealmsPages.Hidden("vs", v.name()), new RealmsPages.Hidden("id", id)));
        if (back != null && !back.isBlank()) {
            fields.add(new RealmsPages.Hidden("back", back));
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
        return pages.deletePage("Delete realm " + before.name() + "?", points, "/realms/delete",
                "Delete realm " + before.name(), RealmsPages.list(back, "realm:" + before.name()), fields, problem);
    }

    @jakarta.ws.rs.POST
    @Path("changes")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance realmChanges(jakarta.ws.rs.core.MultivaluedMap<String, String> f) {
        String replacing = f.getFirst("replacing");
        VirtualServers.VirtualServer v = pages.one(f.getFirst("virtualServer"));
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
        return changesPart.data("changes", RealmsPages.listed(form.changes(before,
                form.secrets(java.util.Set.copyOf(v.secretNames()), replacing))));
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
        VirtualServers.VirtualServer v = pages.one(vs);
        RealmForm form = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (form == null) {
            return RealmsPages.problem(pages.why(vs, "This realm is not one the console made on " + vs + ": change it through the servers' write API (PUT /virtual-servers/" + vs + ")"));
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
        String session = acting.actor().sessionHash();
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
        VirtualServers.VirtualServer v = pages.one(form.virtualServer());
        if (v == null) { // every other problem said in the same round
            List<VirtualServerForm.Problem> all = new java.util.ArrayList<>(form.check(java.util.Set.of(),
                    java.util.Set.of()));
            all.addAll(unresolved(form));
            if (!form.virtualServer().isEmpty()) {
                all.add(0, new VirtualServerForm.Problem("virtualServer",
                        pages.why(form.virtualServer(), "not a virtual server of the database")));
            }
            return realmForm(back, form, replacing, RealmsPages.byField(all), null, false);
        }
        RealmForm before = replacing == null ? null : RealmForm.of(v.name(), replacing, v.settings());
        if (replacing != null && before == null) {
            return RealmsPages.problem(pages.why(v.name(), "This realm is not one the console made on " + v.name() + " any more"));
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
            return realmForm(back, form, replacing, RealmsPages.byField(problems), null, false);
        }
        // a realm decides who may log in (its home servers do): your password, as on "Who may log in"
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                (before == null ? "add realm " : "change realm ") + form.name() + " of virtual server " + v.name());
        if (!you.ok()) {
            return realmForm(back, form, replacing, you.problem() == null ? java.util.Map.of()
                    : java.util.Map.of("confirmPassword", you.problem()), null, true);
        }
        io.radiusward.console.operator.Operators.Actor actor = you.actor();
        java.util.Map<String, String> after = form.settings(v.settings(), replacing);
        java.util.Map<String, String> secretChanges = form.secrets(secrets, replacing);
        java.util.Map<String, String> details = form.changes(before, secretChanges);
        if (before != null && details.isEmpty() && after.equals(new java.util.TreeMap<>(v.settings()))) {
            return RealmsPages.to("realm-unchanged", "realm:" + form.name(), back);
        }
        VirtualServerWrites.Outcome o = writes.write(actor, v.name(), v.version(), v.settings(), after, secretChanges,
                io.radiusward.console.audit.AuditEntry.Kind.SECURITY, // who may log in, as on "Who may log in"
                (before == null ? "Added realm " : "Changed realm ") + form.summary() + " of virtual server "
                        + v.name(), new VirtualServerWrites.Filed(Realms.AREA_POOLS, "realm", form.name(), details));
        if (o.ok()) {
            return RealmsPages.done(o, before == null ? "realm-added" : "realm-changed", "realm:" + form.name(), back);
        }
        java.util.Map<String, String> refused = RealmsPages.refused(o, RealmForm::fieldOf);
        return realmForm(back, form, replacing, refused, o.conflict() || refused.isEmpty()
                ? RealmsPages.refusal(o, v.name()) : refused.get(""), false);
    }

    @jakarta.ws.rs.POST
    @Path("delete")
    @RolesAllowed(Roles.ADMIN)
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object deleteRealm(@jakarta.ws.rs.FormParam("vs") String vs,
            @jakarta.ws.rs.FormParam("id") String id, @jakarta.ws.rs.FormParam("back") String back,
            @jakarta.ws.rs.FormParam("password") String password, @jakarta.ws.rs.FormParam("code") String code) {
        VirtualServers.VirtualServer v = pages.one(vs);
        RealmForm before = v == null || id == null ? null : RealmForm.of(v.name(), id, v.settings());
        if (before == null) {
            return RealmsPages.problem(pages.why(vs, "This realm is not one the console made on " + vs + ": delete it through the servers' write API (PUT /virtual-servers/" + vs + ")"));
        }
        Acting.Confirmation you = acting.confirm(password, code, "delete realm " + before.name() + " of virtual server "
                + v.name());
        if (!you.ok()) {
            return deleteRealmPage(v, id, before, back, you.problemOr(Acting.TYPE_IT));
        }
        java.util.Map<String, String> after = RealmForm.removed(v.settings(), v.name(), id);
        java.util.Map<String, String> secretChanges = new java.util.TreeMap<>();
        String prefix = "home." + RealmForm.idOf(v.name()) + "-" + id + "-";
        v.secretNames().stream().filter(k -> k.startsWith(prefix)).forEach(k -> secretChanges.put(k, null));
        VirtualServerWrites.Outcome o = writes.write(acting.actor(), v.name(), v.version(), v.settings(), after,
                secretChanges, io.radiusward.console.audit.AuditEntry.Kind.DELETE,
                "Deleted realm " + before.name() + " of virtual server " + v.name(),
                new VirtualServerWrites.Filed(Realms.AREA_POOLS, "realm", before.name(),
                        java.util.Map.of("home servers", String.join(", ", before.filled().stream()
                                .map(RealmForm.Home::address).toList()), "their secrets", "removed")));
        return o.ok() ? RealmsPages.gone(o, "realm-deleted", before.name(), back) : RealmsPages.problem(RealmsPages.refusal(o, v.name()));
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
            held.keep(acting.actor().sessionHash(), heldKey(form.virtualServer(), form.name()), typed, java.time.Instant.now());
        }
        form = form.withoutSecrets(); // never sent back into the page
        VirtualServers.VirtualServer v = pages.one(form.virtualServer());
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
                .data("owners", pages.realmOwners())
                .data("takesOverDefault", v != null && !ownProxy(v))
                .data("problems", problems)
                .data("message", message)
                .data("stepUp", stepUp)
                .data("needsCode", stepUp && acting.needsCode())
                .data("certificates", serverCerts)
                .data("cas", cas)
                .data("vlanAttributes", RealmForm.VLAN_ATTRIBUTES);
    }

    /** A home server of the realm form with what the console or the servers said of each of its fields. */
    public record HomeRow(RealmForm.Home h, int index, String address, String secret, String ca, String certificate,
            String kept) {

        /** Its place counted from 1, for the example under its address. */
        public int number() {
            return index + 1;
        }
    }
}
