/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.signin.Authenticator;
import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.security.PermitAll;
import jakarta.inject.Inject;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;

/**
 * Logs out: deletes the session, so its token is refused everywhere from now on, even a copy of the cookie, and
 * clears the cookie. A POST, and the cookie is SameSite=Lax, so another site cannot log an operator out.
 */
@Path("/logout")
@PermitAll
public class LogoutResource {

    @Inject
    SessionStore sessions;

    @Inject
    Authenticator authenticator;

    @Inject
    LoginResource login;

    @Inject
    io.radiusward.console.operator.ConsoleUsers users;

    @Inject
    io.radiusward.console.sso.SsoConfig sso;

    @Inject
    io.radiusward.console.sso.SsoDiscovery discovery;

    @Inject
    io.radiusward.console.settings.Settings settings;

    @POST
    public Response logout(@CookieParam(SessionTokens.COOKIE) String token, @Context HttpServerRequest request) {
        String next = "/login";
        if (token != null && !token.isEmpty()) {
            String hash = SessionTokens.hash(token);
            Instant now = Instant.now();
            java.util.Optional<SessionStore.Session> s = sessions.find(hash, now);
            s.ifPresent(x -> authenticator.loggedOut(x.name(), LoginResource.address(request), now));
            sessions.delete(hash);
            if (s.isPresent() && sso.enabled() && users.ssoSubject(s.get().name()).isPresent()) {
                next = providerLogout(request).orElse(next); // a member from the provider: log out there too
            }
        }
        if (request.getHeader("HX-Request") != null) { // from a console page: a full navigation, the provider is elsewhere
            return Response.ok().header("HX-Redirect", next).cookie(login.cookie("", 0)).build();
        }
        return Response.seeOther(URI.create(next)).cookie(login.cookie("", 0)).build();
    }

    /** The provider's logout, coming back to the console's login page (an address its client must allow). */
    private java.util.Optional<String> providerLogout(HttpServerRequest request) {
        String base = WebAddress.withoutEndSlashes(
                settings.text(io.radiusward.console.settings.SettingsRegistry.PUBLIC_URL).strip());
        if (base.isEmpty()) {
            base = request.scheme() + "://" + request.authority();
        }
        String back = base + "/login";
        return discovery.endSession(sso.issuer()).map(end -> end + (end.contains("?") ? "&" : "?")
                + "client_id=" + java.net.URLEncoder.encode(sso.clientId(), java.nio.charset.StandardCharsets.UTF_8)
                + "&post_logout_redirect_uri=" + java.net.URLEncoder.encode(back, java.nio.charset.StandardCharsets.UTF_8));
    }
}
