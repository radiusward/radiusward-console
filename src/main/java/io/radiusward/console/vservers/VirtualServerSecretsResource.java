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
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.Map;

/** A virtual server's catch-all secret and API token: rotated, shown once, and the end of the old one's overlap. */
@Path("/vservers")
@RolesAllowed(Roles.VIEWER)
@Produces(MediaType.TEXT_HTML)
public class VirtualServerSecretsResource {

    @Inject
    VirtualServerWrites writes;

    @Inject
    ShownOnce shownOnce;

    @Inject
    Acting acting;

    @Inject
    VirtualServerLookup lookup;

    @Inject
    @Location("vserver-secret")
    Template secretPage;

    @Inject
    @Location("vserver-token")
    Template tokenPage;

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
        Acting.Confirmation you = acting.confirm(password, code, "rotate the catch-all secret of virtual server " + name);
        if (!you.ok()) {
            return secretPage(v, "rotate", you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        VirtualServerWrites.Outcome o = writes.rotate(actor, name, chosen);
        if (!o.ok()) {
            return secretPage(v, "rotate", o.message());
        }
        Map<String, String> kept = new java.util.HashMap<>();
        kept.put("secret", o.written().secret());
        if (o.written().previousUntil() != null && !chosen.equals("0s")) {
            kept.put("until", o.written().previousUntil());
        }
        shownOnce.keep(lookup.session(), "rotated/" + name, kept, Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/rotated")).build();
    }

    /** After a rotation: the new secret this once, and until when the old one still works. */
    @GET
    @Path("{name}/rotated")
    @RolesAllowed(Roles.ADMIN)
    public Response rotated(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = withCatchAll(name);
        Map<String, String> kept = shownOnce.take(lookup.session(), "rotated/" + name, Instant.now());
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
        Acting.Confirmation you = acting.confirm(password, code, "end the catch-all secret overlap of virtual server " + name);
        if (!you.ok()) {
            return secretPage(v, "end", you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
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
                .data("needsCode", acting.needsCode());
    }

    @GET
    @Path("{name}/api-token")
    @RolesAllowed(Roles.ADMIN)
    public TemplateInstance tokenForm(@PathParam("name") String name) {
        return tokenPage(lookup.editable(name), "rotate", null);
    }

    @POST
    @Path("{name}/api-token")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object rotateToken(@PathParam("name") String name, @FormParam("overlap") String overlap,
            @FormParam("password") String password, @FormParam("code") String code) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        String chosen = java.util.Set.of("24h", "7d", "0s").contains(overlap) ? overlap : "24h";
        Acting.Confirmation you = acting.confirm(password, code, "rotate the API token of virtual server " + name);
        if (!you.ok()) {
            return tokenPage(v, "rotate", you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
        VirtualServerWrites.Outcome o = writes.rotateToken(actor, name, chosen);
        if (!o.ok()) {
            return tokenPage(v, "rotate", o.message());
        }
        Map<String, String> kept = new java.util.HashMap<>();
        kept.put("token", o.written().secret());
        if (o.written().previousUntil() != null) {
            kept.put("until", o.written().previousUntil());
        }
        shownOnce.keep(lookup.session(), "token/" + name, kept, Instant.now());
        return Response.seeOther(URI.create("/vservers/" + name + "/api-token/rotated")).build();
    }

    /** After a rotation: the new token this once, and until when the old one still works. */
    @GET
    @Path("{name}/api-token/rotated")
    @RolesAllowed(Roles.ADMIN)
    public Response tokenRotated(@PathParam("name") String name) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        Map<String, String> kept = shownOnce.take(lookup.session(), "token/" + name, Instant.now());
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
        return tokenPage(lookup.editable(name), "end", null);
    }

    @POST
    @Path("{name}/api-token/end-overlap")
    @RolesAllowed(Roles.ADMIN)
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Object endTokenOverlap(
            @PathParam("name") String name, @FormParam("password") String password, @FormParam("code") String code) {
        VirtualServers.VirtualServer v = lookup.editable(name);
        Acting.Confirmation you = acting.confirm(password, code, "end the API token overlap of virtual server " + name);
        if (!you.ok()) {
            return tokenPage(v, "end", you.problemOr(Acting.TYPE_IT));
        }
        Operators.Actor actor = you.actor();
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
                .data("needsCode", acting.needsCode());
    }

    /** A virtual server of the database with a catch-all: the only ones with a secret to rotate. */
    private VirtualServers.VirtualServer withCatchAll(String name) {
        VirtualServers.VirtualServer v = lookup.editable(name);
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
}
