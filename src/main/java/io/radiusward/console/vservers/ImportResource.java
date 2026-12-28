/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.common.Roles;
import io.radiusward.console.operator.Acting;
import io.radiusward.console.operator.Operators;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Users → Import CSV, for people or devices (ADR 0083): the file read and every row checked first, nothing written;
 * then, with the password, each row added as Add user or Add device would. The first passwords the servers generate
 * are kept in memory for one download, for five minutes, never stored.
 */
@Path("/users/import")
@RolesAllowed(Roles.ADMIN)
@Produces(MediaType.TEXT_HTML)
public class ImportResource {

    private static final String EXAMPLE_PERSON = "l.holm,Lars Holm,contractors,2027-03-31,password,peap";
    private static final String EXAMPLE_DEVICE = "00:1b:a9:44:20:7f,printer-2f,printers";

    static final String PASSWORDS = "import-passwords";

    /** The largest file taken, in characters. */
    static final int MAX = 1024 * 1024;

    @Inject
    Users users;

    @Inject
    Acting acting;

    @Inject
    ShownOnce held;

    @Inject
    AuditLog audit;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @Inject
    @Location("users-import")
    Template page;

    /** What one row became: added (with a password generated, or none), already there, or refused and why. */
    public record Done(int line, String name, String result, String problem) {

        public String macText() {
            return DeviceLog.shown(name);
        }
    }

    private TemplateInstance base(Users.Store store, boolean devices, String step) {
        return page.data("store", store).data("devices", devices).data("step", step).data("csv", "")
                .data("checked", null).data("done", List.of()).data("problem", null).data("stepUp", false)
                .data("needsCode", false).data("added", 0).data("skipped", 0).data("refused", 0)
                .data("passwords", 0)
                .data("columns", String.join(",", devices ? UserImport.DEVICES : UserImport.PEOPLE))
                .data("example", devices ? EXAMPLE_DEVICE : EXAMPLE_PERSON);
    }

    @GET
    public TemplateInstance form(@QueryParam("store") String storeId, @QueryParam("kind") String kind) {
        return base(users.stores().chosen(storeId), "devices".equals(kind), "form");
    }

    /** The header and an example row, to fill in. */
    @GET
    @Path("template.csv")
    @Produces("text/csv")
    public Response template(@QueryParam("kind") String kind) {
        boolean devices = "devices".equals(kind);
        return Response.ok(String.join(",", devices ? UserImport.DEVICES : UserImport.PEOPLE) + "\r\n"
                + (devices ? EXAMPLE_DEVICE : EXAMPLE_PERSON) + "\r\n")
                .header("Content-Disposition", "attachment; filename=\"" + (devices ? "devices" : "users") + ".csv\"")
                .build();
    }

    @POST
    @Path("check")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance check(MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        boolean devices = "devices".equals(f.getFirst("kind"));
        String csv = f.getFirst("csv") == null ? "" : f.getFirst("csv");
        if (csv.length() > MAX) {
            return base(store, devices, "form").data("problem", TOO_LONG);
        }
        UserImport.Checked checked = UserImport.check(csv, devices);
        if (checked.problem() != null) {
            return base(store, devices, "form").data("csv", csv).data("problem", "Not read: " + checked.problem() + ".");
        }
        checked = against(store, checked, devices);
        if (checked.problem() != null) {
            return base(store, devices, "form").data("csv", csv).data("problem", checked.problem());
        }
        Operators.Actor actor = acting.actor();
        return base(store, devices, "check").data("csv", csv).data("checked", checked)
                .data("stepUp", !actor.stepUpFresh(Instant.now()))
                .data("needsCode", acting.needsCode());
    }

    /** The rows against what the store holds; with a problem when it could not be read, so nobody knows. */
    private UserImport.Checked against(Users.Store store, UserImport.Checked checked, boolean devices) {
        if (store == null) {
            return checked;
        }
        Users.Existing there = users.existing(store.id(), checked.rows().stream().filter(UserImport.Row::ok)
                .map(UserImport.Row::name).toList(), devices);
        Users.Groups groups = users.groupList(store.id());
        if (there.problem() != null || groups.problem() != null) {
            return new UserImport.Checked(List.of(), there.problem() != null ? there.problem() : groups.problem());
        }
        return UserImport.against(checked, there.names(), groups.groups().stream().filter(g -> !g.undefined())
                .map(Users.Group::name).toList());
    }

    private static final String TOO_LONG = "At most 1 MiB a file.";

    private static final String NOT_TRIED = "not tried: the RADIUS servers or the store do not answer";

    @POST
    @Path("run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(MultivaluedMap<String, String> f) {
        Users.Store store = users.stores().chosen(f.getFirst("store"));
        boolean devices = "devices".equals(f.getFirst("kind"));
        String csv = f.getFirst("csv") == null ? "" : f.getFirst("csv");
        UserImport.Checked checked = UserImport.check(csv, devices);
        if (store == null || checked.problem() != null || csv.length() > MAX) {
            return base(store, devices, "form").data("csv", csv).data("problem", store == null
                    ? "No store the console may change." : csv.length() > MAX ? TOO_LONG : "Not read: " + checked.problem() + ".");
        }
        checked = against(store, checked, devices);
        if (checked.problem() != null) {
            return base(store, devices, "form").data("csv", csv).data("problem", checked.problem());
        }
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"), "import "
                + StoreTabs.count(checked.good(), devices ? "device" : "user") + " into store " + store.name());
        if (!you.ok()) {
            return base(store, devices, "check").data("csv", csv).data("checked", checked).data("stepUp", true)
                    .data("needsCode", acting.needsCode())
                    .data("problem", you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        List<Done> done = new ArrayList<>();
        Map<String, String> passwords = new LinkedHashMap<>();
        int added = 0;
        int skipped = 0;
        int refused = 0;
        boolean silent = false;
        for (UserImport.Row r : checked.rows()) {
            if (!r.ok()) {
                done.add(new Done(r.line(), r.name(), "refused", r.problem()));
                refused++;
                continue;
            }
            if (silent) { // each would wait for its timeout
                done.add(new Done(r.line(), r.name(), "refused", NOT_TRIED));
                refused++;
                continue;
            }
            Users.Outcome o = users.create(actor, store, r.form());
            silent = Users.silent(o);
            String kept = o.name() != null ? o.name() : r.name();
            if (o.ok()) {
                added++;
                if (o.password() != null) {
                    passwords.put(kept, o.password());
                }
                done.add(new Done(r.line(), kept, "added", null));
            } else if (o.message() != null && o.message().contains("exists already")) {
                skipped++;
                done.add(new Done(r.line(), r.name(), "skipped", "not changed"));
            } else {
                refused++;
                done.add(new Done(r.line(), r.name(), "refused", o.message() != null ? o.message()
                        : String.join("; ", o.problems().stream().map(p -> (p.field().isEmpty() ? "" : p.field() + ": ")
                                + p.message()).toList())));
            }
        }
        if (!passwords.isEmpty()) {
            held.keep(actor.sessionHash(), PASSWORDS, passwords, Instant.now());
        }
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), AuditEntry.Kind.CHANGE, Users.AREA,
                "import", store.name(), store.virtualServers().isEmpty() ? null : store.virtualServers().getFirst(),
                "Imported " + StoreTabs.count(added, devices ? "device" : "user") + " into store " + store.name()
                        + (skipped + refused == 0 ? "" : " (" + skipped + " already there, " + refused + " refused)"),
                Map.of("rows", Integer.toString(checked.rows().size()), "first passwords generated",
                        Integer.toString(passwords.size()))));
        return base(store, devices, "done").data("done", done).data("added", added).data("skipped", skipped)
                .data("refused", refused).data("passwords", passwords.size());
    }

    /** The first passwords of the last import, once, as CSV: kept nowhere after this. */
    @GET
    @Path("passwords.csv")
    @Produces("text/csv")
    public Response passwords() {
        Map<String, String> kept = held.take(acting.actor().sessionHash(), PASSWORDS, Instant.now());
        if (kept.isEmpty()) {
            return Response.status(410).type(MediaType.TEXT_PLAIN)
                    .entity("No passwords to download: they are shown once, for five minutes after the import.")
                    .build();
        }
        StringBuilder out = new StringBuilder("name,password\r\n");
        kept.forEach((n, p) -> out.append(n).append(',').append(p).append("\r\n"));
        return Response.ok(out.toString())
                .header("Content-Disposition", "attachment; filename=\"first-passwords.csv\"")
                .header("Cache-Control", "no-store")
                .build();
    }

}
