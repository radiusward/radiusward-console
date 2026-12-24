-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- The first admin and temporary passwords: an operator's full name, a password that must be changed at the next
-- login, the stage of a login that is not finished yet, and the one-time setup token.

ALTER TABLE console_users
    ADD COLUMN full_name           text NOT NULL DEFAULT '',
    -- given by an admin or the admin tool: works for one login, which must set a new password
    ADD COLUMN password_temporary  boolean NOT NULL DEFAULT false,
    ADD COLUMN password_expires_at timestamptz,          -- temporary passwords only; NULL = no end
    ADD CONSTRAINT console_users_name CHECK (name ~ '^[a-z0-9._-]{1,64}$');

-- 'password-change': logged in with a temporary password; only the new-password page opens
ALTER TABLE console_sessions
    ADD COLUMN stage text NOT NULL DEFAULT 'full' CHECK (stage IN ('password-change', 'full'));

-- Setup mode (no admin yet): the hash of the token in the setup-token file. One valid token at a time.
CREATE TABLE console_setup (
    token_hash text PRIMARY KEY,                 -- SHA-256 (hex) of the token
    made_by    text NOT NULL,                    -- the host whose data directory holds the file
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at    timestamptz
);
