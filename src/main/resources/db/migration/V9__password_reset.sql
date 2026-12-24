-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- E-mail addresses (optional, set by an admin) and password reset links. A link's token is never stored, only its
-- SHA-256. Only the newest link of a member works; rows go a day after they were made (nightly purge).

ALTER TABLE console_users ADD COLUMN email text CHECK (email IS NULL OR length(email) <= 254);

CREATE TABLE console_password_resets (
    token_hash     text PRIMARY KEY,
    name           text NOT NULL REFERENCES console_users (name) ON DELETE CASCADE,
    created_at     timestamptz NOT NULL,
    expires_at     timestamptz NOT NULL,
    used_at        timestamptz,
    requested_from inet
);

CREATE INDEX console_password_resets_name ON console_password_resets (name, created_at);
