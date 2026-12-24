/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.time.Instant;

/** Where each stage of a login goes, and moving a session on to the next stage with a new token. */
public final class StagePages {

    public static final String NEW_PASSWORD = "/login/new-password";
    public static final String CODE = "/login/code";
    public static final String CODE_SETUP = "/login/code-setup";

    private StagePages() {}

    public static String path(SessionStore.Stage stage) {
        return switch (stage) {
            case PASSWORD_CHANGE -> NEW_PASSWORD;
            case CODE_SETUP -> CODE_SETUP;
            case CODE -> CODE;
            case FULL -> "/";
        };
    }

    /** The page for a session that has only {@code role} (a stage's role), or {@code null} for a full role. */
    public static String forRole(java.util.Set<String> roles) {
        if (roles.contains(SessionStore.PASSWORD_CHANGE_ROLE)) {
            return NEW_PASSWORD;
        }
        if (roles.contains(SessionStore.CODE_SETUP_ROLE)) {
            return CODE_SETUP;
        }
        if (roles.contains(SessionStore.CODE_ROLE)) {
            return CODE;
        }
        return null;
    }

    /**
     * Ends the session with {@code oldToken} (if any) and starts one at {@code stage} with a new token (no fixation);
     * returns its cookie.
     */
    public static NewCookie advance(SessionStore sessions, LoginResource login, String oldToken, String name, SessionStore.Stage stage,
            String address, String userAgent) {
        if (oldToken != null && !oldToken.isEmpty()) {
            sessions.delete(SessionTokens.hash(oldToken));
        }
        String fresh = SessionTokens.newToken();
        sessions.create(SessionTokens.hash(fresh), name, Instant.now(), address, userAgent, stage);
        return login.cookie(fresh, -1);
    }

    public static Response go(SessionStore.Stage stage, NewCookie cookie) {
        return Response.seeOther(URI.create(path(stage))).cookie(cookie).build();
    }
}
