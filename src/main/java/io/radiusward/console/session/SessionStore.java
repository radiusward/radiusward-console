/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * The console's sessions, by the hash of their token (the token itself is only in the operator's cookie). Every method
 * takes the current time, so expiry is the same on every replica and testable.
 */
public interface SessionStore {

    /** The role of a session whose login must still set a new password: it opens only the new-password page. */
    String PASSWORD_CHANGE_ROLE = "password-change";

    /** The role of a session that must set up a one-time code first. */
    String CODE_SETUP_ROLE = "code-setup";

    /** The role of a session that must enter its one-time code first. */
    String CODE_ROLE = "code";

    /**
     * How far a login got: a temporary password to replace, a one-time code to set up or to enter, then {@code FULL}.
     * Before FULL a session has only that stage's role, which opens only that stage's page.
     */
    enum Stage {
        PASSWORD_CHANGE,
        CODE_SETUP,
        CODE,
        FULL;

        public String column() {
            return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }

        public static Stage of(String column) {
            return valueOf(column.toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
        }
    }

    /** A live session: who it belongs to and the roles it gives now (only {@link #PASSWORD_CHANGE_ROLE} before FULL). */
    /**
     * @param role the operator's role now
     * @param codeSetUp whether the operator has a one-time code
     */
    record Session(String name, Set<String> roles, Stage stage, Instant stepUpAt, String role, boolean codeSetUp) {}

    /** A session as the Operators tab lists it; {@code id} is a short handle (part of the token's hash), never the token. */
    record Info(String id, Instant createdAt, Instant lastSeenAt, String address, String userAgent) {}

    /** The live sessions of {@code name}, newest use first. */
    java.util.List<Info> listOf(String name, Instant now);

    /** How many live sessions each operator has. */
    java.util.Map<String, Integer> counts(Instant now);

    /** Ends the session of {@code name} whose handle is {@code id}; returns whether there was one. */
    boolean deleteOne(String name, String id);

    /** The operator just confirmed their password in this session (dangerous actions ask again after 5 minutes). */
    void markStepUp(String idHash, Instant now);

    /** The handle shown for a session: the first 16 characters of its token's hash. */
    static String handle(String idHash) {
        return idHash.substring(0, 16);
    }

    /** The roles a session of an operator with {@code role} gives at {@code stage}. */
    static Set<String> roles(String role, Stage stage) {
        return switch (stage) {
            case FULL -> Set.of(role);
            case PASSWORD_CHANGE -> Set.of(PASSWORD_CHANGE_ROLE);
            case CODE_SETUP -> Set.of(CODE_SETUP_ROLE);
            case CODE -> Set.of(CODE_ROLE);
        };
    }

    /** Records a new login, with where it came from ({@code null} when unknown). */
    void create(String idHash, String name, Instant now, String address, String userAgent, Stage stage);

    /**
     * The session, if it exists, has been used within the idle timeout, is younger than the maximum age and its
     * operator still exists and is active; marks it used. The roles are the operator's roles now.
     */
    Optional<Session> find(String idHash, Instant now);

    /** Ends one session (logout). */
    void delete(String idHash);

    /** Ends every session of {@code name} except the one with hash {@code keep}; returns how many. */
    int deleteAllExcept(String name, String keep);

    /** Ends every session of {@code name} (log out everywhere); returns how many. */
    int deleteAllOf(String name);

    /** Removes expired sessions; returns how many. */
    int purge(Instant now);
}
