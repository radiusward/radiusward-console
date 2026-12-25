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

    static final String PASSWORDS = "import-passwords";

    /** The largest file taken, in characters. */
    static final int MAX = 1024 * 1024;

    @Inject
    Users users;

    @Inject
    Operators operators;

    @Inject
    ShownOnce held;

    @Inject
    AuditLog audit;

    @Inject
    io.quarkus.security.identity.SecurityIdentity identity;

    @jakarta.ws.rs.core.Context
    io.vertx.core.http.HttpServerRequest request;

    @Inject
    @Location("users-import")
    Template page;

    /** What one row became: added (with a password generated, or none), already there, or refused and why. */
    public record Done(int line, String name, String result, String problem) {}

    private static Users.Store chosen(Users.Stores all, String id) {
        return all.writable().stream().filter(s -> s.id().equals(id)).findFirst()
                .orElse(all.writable().isEmpty() ? null : all.writable().getFirst());
    }

    private TemplateInstance base(Users.Store store, boolean devices, String step) {
        return page.data("store", store).data("devices", devices).data("step", step).data("csv", "")
                .data("checked", null).data("done", List.of()).data("problem", null).data("stepUp", false)
                .data("needsCode", false).data("added", 0).data("skipped", 0).data("refused", 0)
                .data("passwords", 0)
                .data("columns", String.join(",", devices ? UserImport.DEVICES : UserImport.PEOPLE))
                .data("example", devices ? "00:1b:a9:44:20:7f,printer-2f,printers"
                        : "l.holm,Lars Holm,contractors,2027-03-31,password,peap");
    }

    @GET
    public TemplateInstance form(@QueryParam("store") String storeId, @QueryParam("kind") String kind) {
        return base(chosen(users.stores(), storeId), "devices".equals(kind), "form");
    }

    @POST
    @Path("check")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance check(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        boolean devices = "devices".equals(f.getFirst("kind"));
        String csv = f.getFirst("csv") == null ? "" : f.getFirst("csv");
        if (csv.length() > MAX) {
            return base(store, devices, "form").data("problem", "At most 1 MiB a file.");
        }
        UserImport.Checked checked = UserImport.check(csv, devices);
        if (checked.problem() != null) {
            return base(store, devices, "form").data("csv", csv).data("problem", "Not read: " + checked.problem() + ".");
        }
        Operators.Actor actor = actor();
        return base(store, devices, "check").data("csv", csv).data("checked", checked)
                .data("stepUp", !actor.stepUpFresh(Instant.now()))
                .data("needsCode", operators.needsCode(identity.getPrincipal().getName()));
    }

    @POST
    @Path("run")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public TemplateInstance run(MultivaluedMap<String, String> f) {
        Users.Store store = chosen(users.stores(), f.getFirst("store"));
        boolean devices = "devices".equals(f.getFirst("kind"));
        String csv = f.getFirst("csv") == null ? "" : f.getFirst("csv");
        UserImport.Checked checked = UserImport.check(csv, devices);
        if (store == null || checked.problem() != null || csv.length() > MAX) {
            return base(store, devices, "form").data("csv", csv).data("problem", store == null
                    ? "No store the console may change." : "Not read: " + checked.problem() + ".");
        }
        Operators.Actor actor = actor();
        if (!actor.stepUpFresh(Instant.now())) {
            String password = f.getFirst("confirmPassword");
            if (password == null || !operators.confirm(actor, password, f.getFirst("code"), "import "
                    + checked.good() + (devices ? " devices" : " users") + " into store " + store.name())) {
                return base(store, devices, "check").data("csv", csv).data("checked", checked).data("stepUp", true)
                        .data("needsCode", operators.needsCode(identity.getPrincipal().getName()))
                        .data("problem", "That password or code is not right.");
            }
            actor = new Operators.Actor(actor.name(), actor.sessionHash(), actor.address(), Instant.now());
        }
        List<Done> done = new ArrayList<>();
        Map<String, String> passwords = new LinkedHashMap<>();
        int added = 0;
        int skipped = 0;
        int refused = 0;
        for (UserImport.Row r : checked.rows()) {
            if (!r.ok()) {
                done.add(new Done(r.line(), r.name(), "refused", r.problem()));
                refused++;
                continue;
            }
            Users.Outcome o = users.create(actor, store, r.form());
            String kept = o.name() != null ? o.name() : r.name();
            if (o.ok()) {
                added++;
                if (o.password() != null) {
                    passwords.put(kept, o.password());
                }
                done.add(new Done(r.line(), kept, "added", null));
            } else if (o.message() != null && o.message().contains("exists already")) {
                skipped++;
                done.add(new Done(r.line(), r.name(), "skipped", "already there: not changed"));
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
                "Imported " + added + (devices ? " devices" : " users") + " into store " + store.name()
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
        Map<String, String> kept = held.take(actor().sessionHash(), PASSWORDS, Instant.now());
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

    private Operators.Actor actor() {
        String address = request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
        return new Operators.Actor(identity.getPrincipal().getName(),
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.SESSION), address,
                identity.getAttribute(io.radiusward.console.session.SessionMechanism.STEP_UP_AT));
    }
}
