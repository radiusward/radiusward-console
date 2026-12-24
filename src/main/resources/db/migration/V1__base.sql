-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- The console's first tables, as they were before migrations: operators and their login sessions.
-- A database that already has them is taken over at this version (quarkus.flyway.baseline-on-migrate).

-- The console's operators. One role each; admin includes operator, operator includes viewer.
-- password_hash is bcrypt in modular crypt format ($2a$12$...).
CREATE TABLE IF NOT EXISTS console_users (
    name          text PRIMARY KEY,
    password_hash text NOT NULL,
    role          text NOT NULL CHECK (role IN ('viewer', 'operator', 'admin'))
);

-- The console's login sessions. id_hash is the SHA-256 (hex) of the token in the operator's cookie; the token itself
-- is never stored. A session goes when its operator is removed.
CREATE TABLE IF NOT EXISTS console_sessions (
    id_hash      text PRIMARY KEY,
    name         text NOT NULL REFERENCES console_users (name) ON DELETE CASCADE ON UPDATE CASCADE,
    created_at   timestamptz NOT NULL,
    last_seen_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS console_sessions_name ON console_sessions (name);
