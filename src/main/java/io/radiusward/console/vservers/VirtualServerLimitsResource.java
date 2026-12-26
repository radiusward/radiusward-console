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
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A virtual server's usage counters and rules: Edit of its Authorization tab. */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerLimitsResource {

    @Inject
    VirtualServerWrites writes;

    @Inject
    Acting acting;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    VirtualServerTabs tabs;

    @Inject
    @Location("vserver-limits-form")
    Template limitsFormPage;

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
            return limitsPage(v, form, List.of(), VirtualServerLookup.conflict(name), false);
        }
        // limits and rules decide who gets in: your password again
        Acting.Confirmation you = acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"),
                "change the usage counters and rules of virtual server " + name);
        if (!you.ok()) {
            return limitsPage(v, form, VirtualServerLookup.wrong("confirmPassword", you), null, true);
        }
        Operators.Actor actor = you.actor();
        VirtualServerWrites.Outcome o = writes.replaceLimits(actor, name, version, v.settings(), form);
        if (!o.ok()) {
            return limitsPage(v, form, o.problems(), o.conflict() ? VirtualServerLookup.conflict(name) : o.message(), false);
        }
        if (!o.written().applied()) {
            return tabs.authzTab(name, null, null).data("problem", "Stored, but the RADIUS servers did not apply it, so "
                    + name + " still runs what it had: " + o.written().refused() + ". Edit it again to correct this.");
        }
        return Response.seeOther(URI.create("/vservers/" + name + "/authz?done=limits")).build();
    }

    /** Only a stored virtual server with authentication of its own has counters and rules to change here. */
    private VirtualServers.VirtualServer limitsEditable(String name) {
        VirtualServers.VirtualServer v = lookup.editable(name);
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
                .data("needsCode", acting.needsCode());
    }
}
