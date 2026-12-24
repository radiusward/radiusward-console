/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.http.Cookie;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Set;

/**
 * Who is calling, from the session cookie: the token's hash is looked up in the {@link SessionStore} on a worker
 * thread. No cookie, or a session that ended (logged out, expired, user removed), is an anonymous caller; a page that
 * needs a role then sends the browser to the login page (htmx requests get {@code HX-Redirect}). The one class that
 * touches Vert.x: Quarkus' authentication API is built on it.
 */
@ApplicationScoped
public class SessionMechanism implements HttpAuthenticationMechanism {

    /** Identity attributes: the session's hash, and when it last confirmed its password. */
    public static final String SESSION = "radiusward.session";

    public static final String STEP_UP_AT = "radiusward.step-up-at";

    @Inject
    SessionStore store;

    @Inject
    SessionConfig sessionConfig;

    @Inject
    io.radiusward.console.codes.CodeService codes;

    /** Identity attribute: the stage the session is at (a full session of someone who now needs a code: CODE_SETUP). */
    public static final String STAGE = "radiusward.stage";

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviderManager) {
        Cookie cookie = context.request().getCookie(SessionTokens.COOKIE);
        if (cookie == null || cookie.getValue().isEmpty()) {
            return Uni.createFrom().nullItem();
        }
        String hash = SessionTokens.hash(cookie.getValue());
        return Uni.createFrom()
                .item(() -> store.find(hash, Instant.now())
                        .<SecurityIdentity>map(s -> {
                            // promoted to a role that needs a code, without one: set it up before anything else
                            SessionStore.Stage stage = s.stage() == SessionStore.Stage.FULL && codes.required(s.role()) && !s.codeSetUp()
                                    ? SessionStore.Stage.CODE_SETUP
                                    : s.stage();
                            QuarkusSecurityIdentity.Builder b = QuarkusSecurityIdentity.builder()
                                    .setPrincipal(new QuarkusPrincipal(s.name()))
                                    .addRoles(stage == s.stage() ? s.roles() : SessionStore.roles(s.role(), stage))
                                    .addAttribute(STAGE, stage)
                                    .addAttribute(SESSION, hash)
                                    .setAnonymous(false);
                            if (s.stepUpAt() != null) {
                                b.addAttribute(STEP_UP_AT, s.stepUpAt());
                            }
                            return b.build();
                        })
                        .orElse(null))
                .runSubscriptionOn(Infrastructure.getDefaultWorkerPool());
    }

    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        if (context.request().getHeader("HX-Request") != null) {
            return Uni.createFrom().item(new ChallengeData(401, "HX-Redirect", "/login"));
        }
        String uri = context.request().uri();
        if (context.request().method() == io.vertx.core.http.HttpMethod.GET && ReturnTo.page(uri)) {
            // the page asked for, opened once signed in (HomeResource); not for a form post or a fragment
            context.response().headers().add("Set-Cookie", ReturnTo.COOKIE + "=" + java.net.URLEncoder.encode(uri,
                    java.nio.charset.StandardCharsets.UTF_8) + "; Path=/; Max-Age=" + ReturnTo.KEPT.toSeconds()
                    + "; HttpOnly; SameSite=Lax" + (sessionConfig.secureCookie() ? "; Secure" : ""));
        }
        return Uni.createFrom().item(new ChallengeData(302, "Location", "/login"));
    }

    /** Above Quarkus' OIDC code flow (which only /login/sso uses): unauthenticated pages go to the console's /login. */
    @Override
    public int getPriority() {
        return 2000;
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return Set.of();
    }
}
