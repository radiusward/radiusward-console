/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.identity.AuthenticationRequestContext;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.radiusward.console.session.SessionStore;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Map;

/**
 * The console's operators as a Quarkus identity provider: Quarkus' security asks it about a name and password, and
 * the {@link Authenticator} applies the console's rules (lock, wait, audit) on a worker thread. A login with a
 * temporary password gets only {@link SessionStore#PASSWORD_CHANGE_ROLE}. A refusal is Quarkus'
 * {@link AuthenticationFailedException}; a wait for the address carries {@link #WAIT} so the page can say so.
 */
@ApplicationScoped
public class ConsoleIdentityProvider implements IdentityProvider<UsernamePasswordAuthenticationRequest> {

    /** Request attributes: where the login comes from. */
    public static final String ADDRESS = "radiusward.address";

    public static final String USER_AGENT = "radiusward.user-agent";

    /** Identity attribute: the operator logged in with a temporary password. */
    public static final String MUST_CHANGE_PASSWORD = "radiusward.must-change-password";

    /** Request attribute: {@link #CONFIRM} re-checks the password of a logged-in operator instead of logging in. */
    public static final String PURPOSE = "radiusward.purpose";

    public static final String CONFIRM = "confirm";

    /** Request attribute with {@link #CONFIRM}: what the password confirms, for the audit log ("delete NAS client x"). */
    public static final String ACTION = "radiusward.action";

    /** Purpose: the one-time code (or a recovery code) after the password; the "password" holds the code. */
    public static final String CODE = "code";

    /** Purpose: the one-time code to confirm a dangerous action. */
    public static final String CONFIRM_CODE = "confirm-code";

    /** Identity attribute: the stage the login goes to next ({@link SessionStore.Stage}). */
    public static final String STAGE = "radiusward.stage";

    /** Purpose: the current password, checked before the operator sets a new one. */
    public static final String CURRENT_PASSWORD = "current-password";

    /** Failure attribute: too many wrong passwords from the address. */
    public static final String WAIT = "radiusward.wait";

    @Inject
    Authenticator authenticator;

    @Override
    public Class<UsernamePasswordAuthenticationRequest> getRequestType() {
        return UsernamePasswordAuthenticationRequest.class;
    }

    @Override
    public Uni<SecurityIdentity> authenticate(UsernamePasswordAuthenticationRequest request, AuthenticationRequestContext context) {
        return context.runBlocking(() -> {
            String address = request.getAttribute(ADDRESS);
            String userAgent = request.getAttribute(USER_AGENT);
            String password = new String(request.getPassword().getPassword());
            Object purpose = request.getAttribute(PURPOSE);
            Instant now = Instant.now();
            Object action = request.getAttribute(ACTION);
            SignIn result = CONFIRM.equals(purpose)
                    ? authenticator.confirm(request.getUsername(), password, address, now, true,
                            action instanceof String a ? a : null)
                    : CURRENT_PASSWORD.equals(purpose)
                            ? authenticator.confirm(request.getUsername(), password, address, now, false)
                            : CODE.equals(purpose) || CONFIRM_CODE.equals(purpose)
                                    ? authenticator.checkCode(request.getUsername(), password, address, now, CONFIRM_CODE.equals(purpose))
                                    : authenticator.signIn(request.getUsername(), password, address, userAgent, now);
            return switch (result) {
                case SignIn.Success s -> QuarkusSecurityIdentity.builder()
                        .setPrincipal(new QuarkusPrincipal(s.name()))
                        .addRoles(SessionStore.roles(s.role(), s.stage()))
                        .addAttribute(MUST_CHANGE_PASSWORD, s.mustChangePassword())
                        .addAttribute(STAGE, s.stage())
                        .build();
                case SignIn.Wait w -> throw new AuthenticationFailedException(Map.of(WAIT, w.retryIn()));
                case SignIn.Refused r -> throw new AuthenticationFailedException();
            };
        });
    }
}
