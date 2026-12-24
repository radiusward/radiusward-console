/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.session.SessionConfig;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.setup.FirstAdmin;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.credential.PasswordCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.radiusward.console.signin.ConsoleIdentityProvider;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;

/**
 * The login form. Quarkus' security checks the name and password through the {@link ConsoleIdentityProvider} (the
 * console's rules: lock, wait, audit); a good login starts a session in the
 * {@link SessionStore} and sets its token as an HttpOnly, SameSite=Lax cookie. Every refusal shows the same words;
 * only too many wrong passwords from one address get their own ("wait"), which says nothing about the operator.
 */
@Path("/login")
@PermitAll
public class LoginResource {

    @Inject
    @Location("login")
    Template login;

    @Inject
    IdentityProviderManager identities;

    @Inject
    SessionStore sessions;

    @Inject
    SessionConfig config;

    @Inject
    FirstAdmin firstAdmin;

    @Inject
    io.radiusward.console.sso.SsoConfig sso;

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response form(@QueryParam("error") String error, @QueryParam("setup") String setup, @QueryParam("changed") String changed) {
        if (firstAdmin.setupMode()) {
            return Response.seeOther(URI.create("/setup")).build();
        }
        TemplateInstance page = login.data("failed", error != null && !error.equals("wait"))
                .data("wait", "wait".equals(error))
                .data("setupDone", setup != null)
                .data("passwordChanged", changed != null)
                .data("sso", sso.enabled() ? sso.label() : "")
                .data("adminsOnly", sso.enabled() && !sso.passwordAllowed("viewer"));
        return Response.ok(page).build();
    }

    @Inject
    @Location("forgot")
    Template forgot;

    @Inject
    io.radiusward.console.reset.PasswordReset reset;

    /**
     * Who can reset a password; with reset by e-mail on, the form that asks for a link, and after it the same answer
     * for every name ({@code ?sent=<name>}).
     */
    @GET
    @Path("forgot")
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance forgot(@QueryParam("sent") String sent) {
        boolean byEmail = reset.enabled();
        return forgot.data("byEmail", byEmail)
                .data("sent", byEmail && sent != null)
                .data("name", sent == null ? "" : io.radiusward.console.reset.PasswordReset.shownName(sent));
    }

    /** Asks for a reset link; always the same answer, whatever the name. */
    @POST
    @Path("forgot")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response askForLink(@FormParam("name") String name, @Context HttpServerRequest request) {
        if (!reset.enabled()) {
            return Response.seeOther(URI.create("/login/forgot")).build();
        }
        reset.request(name, address(request), Instant.now());
        String shown = io.radiusward.console.reset.PasswordReset.shownName(name == null ? "" : name.strip());
        return Response.seeOther(URI.create("/login/forgot?sent="
                + java.net.URLEncoder.encode(shown, java.nio.charset.StandardCharsets.UTF_8))).build();
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response logIn(
            @FormParam("name") String name,
            @FormParam("password") String password,
            @HeaderParam("User-Agent") String userAgent,
            @Context HttpServerRequest request) {
        String address = address(request);
        UsernamePasswordAuthenticationRequest login = new UsernamePasswordAuthenticationRequest(
                name == null ? "" : name, new PasswordCredential((password == null ? "" : password).toCharArray()));
        login.setAttribute(ConsoleIdentityProvider.ADDRESS, address);
        login.setAttribute(ConsoleIdentityProvider.USER_AGENT, userAgent);
        SecurityIdentity identity;
        try {
            identity = identities.authenticateBlocking(login);
        } catch (AuthenticationFailedException e) {
            boolean wait = e.getAttribute(ConsoleIdentityProvider.WAIT) != null;
            return Response.seeOther(URI.create(wait ? "/login?error=wait" : "/login?error=wrong")).build();
        }
        sessions.purge(Instant.now());
        SessionStore.Stage stage = identity.getAttribute(ConsoleIdentityProvider.STAGE);
        return StagePages.go(stage, StagePages.advance(sessions, this, null, identity.getPrincipal().getName(), stage, address, userAgent));
    }

    /** The client's address; behind a trusted proxy the one it forwards (quarkus.http.proxy.*). */
    public static String address(HttpServerRequest request) {
        return request.remoteAddress() == null ? null : request.remoteAddress().hostAddress();
    }

    NewCookie cookie(String value, int maxAge) {
        return new NewCookie.Builder(SessionTokens.COOKIE)
                .value(value)
                .path("/")
                .httpOnly(true)
                .secure(config.secureCookie())
                .sameSite(NewCookie.SameSite.LAX)
                .maxAge(maxAge)
                .build();
    }
}
