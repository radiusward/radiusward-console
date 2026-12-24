/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.credential.PasswordCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.signin.ConsoleIdentityProvider;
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

/**
 * The second step of a login: the one-time code from the app, or a recovery code. Checked through Quarkus' security
 * (the console's identity provider, purpose "code"): wrong codes count towards the lock like wrong passwords.
 */
@Path(StagePages.CODE)
@RolesAllowed(SessionStore.CODE_ROLE)
@Produces(MediaType.TEXT_HTML)
public class CodeResource {

    @Inject
    @Location("login-code")
    Template page;

    @Inject
    SecurityIdentity identity;

    @Inject
    IdentityProviderManager identities;

    @Inject
    SessionStore sessions;

    @Inject
    LoginResource login;

    @GET
    public Response form() {
        return Response.ok(page.data("name", identity.getPrincipal().getName()).data("error", null)).build();
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response check(
            @FormParam("code") String code,
            @CookieParam(SessionTokens.COOKIE) String token,
            @HeaderParam("User-Agent") String userAgent,
            @Context HttpServerRequest request) {
        String name = identity.getPrincipal().getName();
        String address = LoginResource.address(request);
        UsernamePasswordAuthenticationRequest r =
                new UsernamePasswordAuthenticationRequest(name, new PasswordCredential((code == null ? "" : code).toCharArray()));
        r.setAttribute(ConsoleIdentityProvider.PURPOSE, ConsoleIdentityProvider.CODE);
        r.setAttribute(ConsoleIdentityProvider.ADDRESS, address);
        try {
            identities.authenticateBlocking(r);
        } catch (AuthenticationFailedException e) {
            String error = e.getAttribute(ConsoleIdentityProvider.WAIT) != null
                    ? "Too many wrong tries from this address. Wait a minute, then try again."
                    : "That code is not right. Codes change every 30 seconds; a recovery code works too.";
            return Response.ok(page.data("name", name).data("error", error)).build();
        }
        return StagePages.go(SessionStore.Stage.FULL,
                StagePages.advance(sessions, login, token, name, SessionStore.Stage.FULL, address, userAgent));
    }
}
