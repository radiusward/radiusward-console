/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.session.SessionMechanism;
import io.vertx.core.http.HttpServerRequest;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import java.time.Instant;

/**
 * Who acts in this request, and their "confirm it's you" before something that matters. Every page asks for the
 * password through here, so that each says what it confirms (a wrong password is in the audit log with it) and answers
 * a missing and a wrong password alike.
 */
@RequestScoped
public class Acting {

    /** What a form says to a wrong password or code. */
    public static final String WRONG = "That password or code is not right.";

    /** What a form that always asks says when none was typed. */
    public static final String TYPE_IT = "Your password, to confirm it.";

    @Inject
    SecurityIdentity identity;

    @Inject
    HttpServerRequest request;

    @Inject
    Operators operators;

    /** The operator who acts, from where, and when they last confirmed their password in this session. */
    public Operators.Actor actor() {
        return new Operators.Actor(identity.getPrincipal().getName(), identity.getAttribute(SessionMechanism.SESSION),
                request.remoteAddress() == null ? null : request.remoteAddress().hostAddress(),
                identity.getAttribute(SessionMechanism.STEP_UP_AT));
    }

    /** Whether a form that asks for the password asks for a one-time code too: the operator has one. */
    public boolean needsCode() {
        return operators.needsCode(identity.getPrincipal().getName());
    }

    /**
     * Whether it is them: {@code actor}, now confirmed, or why not. Without a password typed {@code problem} is
     * {@code null}: the form asks for it, and it is no wrong try.
     */
    public record Confirmation(Operators.Actor actor, String problem) {

        public boolean ok() {
            return actor != null;
        }

        /** The problem, or {@code ask} when no password was typed yet. */
        public String problemOr(String ask) {
            return problem != null ? problem : ask;
        }
    }

    /**
     * Asks for the password every time, for what cannot be undone or lets someone in: a delete, a new secret.
     *
     * @param action what it confirms, as it follows "to": {@code delete group staff}
     */
    public Confirmation confirm(String password, String code, String action) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("what is confirmed, for the audit log");
        }
        if (password == null || password.isEmpty()) {
            return new Confirmation(null, null);
        }
        Operators.Actor actor = actor();
        return operators.confirm(actor, password, code, action) ? new Confirmation(actor.confirmed(Instant.now()), null)
                : new Confirmation(null, WRONG);
    }

    /** As {@link #confirm}, but not when they confirmed something in this session a few minutes ago. */
    public Confirmation confirmUnlessRecent(String password, String code, String action) {
        Operators.Actor actor = actor();
        return actor.stepUpFresh(Instant.now()) ? new Confirmation(actor, null) : confirm(password, code, action);
    }
}
