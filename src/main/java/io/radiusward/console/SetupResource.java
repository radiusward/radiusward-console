/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.radiusward.console.setup.FirstAdmin;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;

/** Setup mode: creates the first admin with the token from the setup-token file. Not found once there is an admin. */
@Path("/setup")
@PermitAll
public class SetupResource {

    @Inject
    @Location("setup")
    Template setup;

    @Inject
    FirstAdmin firstAdmin;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response form() {
        if (!firstAdmin.setupMode()) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        return Response.ok(setup.data("error", null).data("name", "").data("fullName", "")).build();
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Response create(
            @FormParam("token") String token,
            @FormParam("name") String name,
            @FormParam("fullName") String fullName,
            @FormParam("password") String password,
            @FormParam("again") String again,
            @Context HttpServerRequest request) {
        if (!firstAdmin.setupMode()) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
        FirstAdmin.Outcome outcome =
                firstAdmin.setUp(token, name, fullName, password, again, LoginResource.address(request), Instant.now());
        return switch (outcome) {
            case CREATED -> Response.seeOther(URI.create("/login?setup=done")).build();
            case ADMIN_EXISTS -> Response.seeOther(URI.create("/login")).build();
            default -> Response.status(Response.Status.BAD_REQUEST)
                    .entity(setup.data("error", outcome.name())
                            .data("name", name == null ? "" : name)
                            .data("fullName", fullName == null ? "" : fullName))
                    .build();
        };
    }
}
