-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- One-time codes (TOTP, RFC 6238) and recovery codes. The code secret must be readable to check codes, so it is
-- encrypted (AES-256-GCM, key from console.secrets.key-file), not hashed; recovery codes are only stored as hashes.

ALTER TABLE console_users
    ADD COLUMN totp_secret    bytea,          -- encrypted; NULL = no code set up
    ADD COLUMN totp_key_id    text,           -- which key encrypted it, so the key can be replaced later
    ADD COLUMN totp_last_step bigint,         -- the last 30-second step accepted: a code works once
    ADD COLUMN totp_set_up_at timestamptz;

CREATE TABLE console_recovery_codes (
    name      text NOT NULL REFERENCES console_users (name) ON DELETE CASCADE ON UPDATE CASCADE,
    code_hash text NOT NULL,                  -- SHA-256 (hex): the codes are random, so a slow hash adds nothing
    used_at   timestamptz,
    PRIMARY KEY (name, code_hash)
);

-- a login can now wait for a code to be set up, or for the code
ALTER TABLE console_sessions DROP CONSTRAINT console_sessions_stage_check;
ALTER TABLE console_sessions ADD CONSTRAINT console_sessions_stage_check
    CHECK (stage IN ('password-change', 'code-setup', 'code', 'full'));
