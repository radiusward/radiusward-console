-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- Signing in: an operator's state and lock, where a session comes from, and the audit log.

ALTER TABLE console_users
    -- deleted operators stay restorable for a while; only active ones can log in or keep a session
    ADD COLUMN status              text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'disabled', 'deleted')),
    -- wrong passwords in a row; at console.login.lock-after the operator is locked until locked_until
    ADD COLUMN failed_logins       integer NOT NULL DEFAULT 0,
    ADD COLUMN locked_until        timestamptz,
    ADD COLUMN created_at          timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN last_login_at       timestamptz,
    ADD COLUMN password_changed_at timestamptz NOT NULL DEFAULT now();

ALTER TABLE console_sessions
    ADD COLUMN address    inet,
    ADD COLUMN user_agent text;

-- What operators and the console did, in plain words. The application only adds and reads entries; with a separate
-- migration user, grant the application's user INSERT and SELECT only. Kept 400 days (purged by the console).
CREATE TABLE console_audit (
    id            bigserial PRIMARY KEY,
    at            timestamptz NOT NULL,
    actor         text,                -- an operator, 'system', or NULL (a failed sign-in)
    actor_address inet,
    kind          text NOT NULL CHECK (kind IN ('change', 'action', 'security', 'delete', 'sign-in')),
    area          text NOT NULL,
    object_type   text,
    object_id     text,
    vserver       text,                -- NULL: console-wide
    sentence      text NOT NULL,       -- written at the time, so later renames don't change history
    details       jsonb                -- never secrets: a changed secret is recorded as "changed"
);
CREATE INDEX console_audit_at ON console_audit (at DESC);
CREATE INDEX console_audit_object ON console_audit (object_type, object_id, at DESC);
