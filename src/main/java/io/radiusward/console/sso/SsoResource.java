/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.quarkus.oidc.IdToken;
import io.quarkus.oidc.OidcSession;
import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.security.Authenticated;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.LoginResource;
import io.radiusward.console.StagePages;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.radiusward.console.settings.SettingsService;
import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.microprofile.jwt.JsonWebToken;

/**
 * Sign-in through the provider: Quarkus' OIDC code flow authenticates these two paths (and only these), then the
 * console takes over. {@code /login/sso} starts the console's own session for the member and drops the provider's
 * session cookie; {@code /login/sso/test} is an admin's test sign-in with the saved settings, which switching sign-on
 * on requires.
 */
@Path(SsoTenants.SIGN_IN)
@Authenticated
@Produces(MediaType.TEXT_HTML)
public class SsoResource {

    @Inject
    SecurityIdentity identity;

    @Inject
    @IdToken
    JsonWebToken idToken;

    @Inject
    OidcSession oidcSession;

    @Inject
    SsoConfig sso;

    @Inject
    SsoSignIn signIn;

    @Inject
    SessionStore sessions;

    @Inject
    LoginResource login;

    @Inject
    Settings settings;

    @Inject
    SettingsService settingsService;

    @Inject
    AuditLog audit;

    @Inject
    @Location("sso-result")
    Template result;

    @Context
    HttpServerRequest request;

    @GET
    public Response signIn(@HeaderParam("User-Agent") String userAgent) {
        Instant now = Instant.now();
        String address = LoginResource.address(request);
        SsoSignIn.Outcome outcome = sso.enabled() ? signIn.signIn(person(), address, now) : new SsoSignIn.Outcome.Refused("off");
        dropProviderSession();
        return switch (outcome) {
            case SsoSignIn.Outcome.Allowed a -> StagePages.go(SessionStore.Stage.FULL,
                    StagePages.advance(sessions, login, null, a.name(), SessionStore.Stage.FULL, address, userAgent));
            case SsoSignIn.Outcome.Refused r -> Response.status(Response.Status.FORBIDDEN)
                    .entity(result.data("label", sso.label()).data("test", false).data("worked", false)
                            .data("person", null).data("role", null).data("roles", ""))
                    .build();
        };
    }

    /** An admin's test sign-in with the saved settings; when a console role comes out of it, it counts as tested. */
    @GET
    @Path("test")
    public Response test(@CookieParam(SessionTokens.COOKIE) String consoleSession) {
        Instant now = Instant.now();
        Optional<SessionStore.Session> admin = consoleSession == null || consoleSession.isEmpty() ? Optional.empty()
                : sessions.find(SessionTokens.hash(consoleSession), now)
                        .filter(s -> s.stage() == SessionStore.Stage.FULL && "admin".equals(s.role()));
        SsoSignIn.Person p = person();
        dropProviderSession();
        if (admin.isEmpty()) {
            return Response.status(Response.Status.FORBIDDEN).entity("Only an admin signed in to the console can test sign-in.")
                    .type(MediaType.TEXT_PLAIN).build();
        }
        String role = signIn.role(p);
        String address = LoginResource.address(request);
        String roles = String.join(", ", new TreeSet<>(p.roles()));
        audit.record(new AuditEntry(now, admin.get().name(), address, AuditEntry.Kind.SECURITY, SettingsService.AREA, "setting",
                SettingsRegistry.SSO_TESTED, null, "Tested sign-in with " + sso.label() + " as " + p.username() + ": "
                        + (role == null ? "no console role (roles: " + (roles.isEmpty() ? "none" : roles) + ")" : role),
                Map.of("subject", String.valueOf(p.subject()))));
        if (role != null) {
            settingsService.save(Map.of(SettingsRegistry.SSO_TESTED, sso.fingerprint()), settings.version(), true,
                    admin.get().name(), address, now);
        }
        return Response.ok(result.data("label", sso.label()).data("test", true).data("worked", role != null)
                        .data("person", p).data("role", role).data("roles", roles.isEmpty() ? "none" : roles))
                .build();
    }

    private SsoSignIn.Person person() {
        String username = Optional.ofNullable(idToken.<String>getClaim("preferred_username")).orElse(idToken.getName());
        Set<String> roles = Set.copyOf(identity.getRoles());
        return new SsoSignIn.Person(idToken.getSubject(), username, idToken.getClaim("name"), idToken.getClaim("email"), roles);
    }

    /** The console keeps its own session; the provider's session cookie is not needed any more. */
    private void dropProviderSession() {
        try {
            oidcSession.logout().await().indefinitely();
        } catch (RuntimeException e) {
            // already gone
        }
    }
}
