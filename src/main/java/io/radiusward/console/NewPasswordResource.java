/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.signin.Authenticator;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;

/**
 * The first login with a temporary password: the operator chooses their own before anything else opens. Saving ends
 * the half-finished session and starts a full one with a new token.
 */
@Path(NewPasswordResource.PATH)
@RolesAllowed(SessionStore.PASSWORD_CHANGE_ROLE)
public class NewPasswordResource {

    static final String PATH = StagePages.NEW_PASSWORD;

    @Inject
    @Location("new-password")
    Template page;

    @Inject
    SecurityIdentity identity;

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    SessionStore sessions;

    @Inject
    Authenticator authenticator;

    @Inject
    LoginResource login;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response form() {
        return Response.ok(page.data("name", identity.getPrincipal().getName()).data("error", null)).build();
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public Response save(
            @FormParam("password") String password,
            @FormParam("again") String again,
            @CookieParam(SessionTokens.COOKIE) String token,
            @HeaderParam("User-Agent") String userAgent,
            @Context HttpServerRequest request) {
        String name = identity.getPrincipal().getName();
        Account account = users.find(name).orElseThrow();
        String error = problem(password, again, account);
        if (error != null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(page.data("name", name).data("error", error)).build();
        }
        Instant now = Instant.now();
        String address = LoginResource.address(request);
        users.setPassword(name, hashes.hashNew(password), false, null, now);
        authenticator.changedTemporaryPassword(name, address, now);
        SessionStore.Stage next = authenticator.afterPassword(account);
        if (next == SessionStore.Stage.FULL) {
            users.recordSuccess(name, now);
        }
        return StagePages.go(next, StagePages.advance(sessions, login, token, name, next, address, userAgent));
    }

    private String problem(String password, String again, Account account) {
        if (password == null || password.isEmpty()) {
            return "Enter a new password.";
        }
        if (!password.equals(again)) {
            return "The two passwords differ.";
        }
        String rule = hashes.problemWith(password);
        if (rule != null) {
            return Character.toUpperCase(rule.charAt(0)) + rule.substring(1) + ".";
        }
        if (PasswordHashes.matches(password, account.passwordHash())) {
            return "Choose a password different from the temporary one.";
        }
        return null;
    }
}
