/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.radiusward.console.operator.Account;
import io.radiusward.console.reset.PasswordReset;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;

/**
 * The page a reset link opens. Opening it changes nothing (mail scanners open links); only Save does. Every reason a
 * link does not work shows the same "expired" page, so a link tells nothing about the account. Never cached.
 */
@Path("/reset")
@PermitAll
@Produces(MediaType.TEXT_HTML)
public class ResetResource {

    @Inject
    PasswordReset reset;

    @Inject
    @Location("reset-password")
    Template form;

    @Inject
    @Location("reset-expired")
    Template expired;

    @GET
    @Path("{token}")
    public Response open(@PathParam("token") String token) {
        Optional<Account> a = reset.open(token, Instant.now());
        return a.map(account -> page(Response.Status.OK, account, token, null)).orElseGet(this::gone);
    }

    @POST
    @Path("{token}")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response save(
            @PathParam("token") String token,
            @FormParam("password") String password,
            @FormParam("again") String again,
            @Context HttpServerRequest request) {
        Instant now = Instant.now();
        return switch (reset.save(token, password, again, LoginResource.address(request), now)) {
            case PasswordReset.Saved.Done done -> Response.seeOther(URI.create("/login?changed=1")).build();
            case PasswordReset.Saved.Gone gone -> gone();
            case PasswordReset.Saved.Problem p -> reset.open(token, now)
                    .map(a -> page(Response.Status.BAD_REQUEST, a, token, p.message()))
                    .orElseGet(this::gone);
        };
    }

    private Response page(Response.Status status, Account a, String token, String error) {
        return Response.status(status)
                .entity(form.data("name", a.name()).data("fullName", a.fullName()).data("token", token).data("error", error))
                .header("Cache-Control", "no-store")
                .build();
    }

    private Response gone() {
        return Response.ok(expired.instance()).header("Cache-Control", "no-store").build();
    }
}
