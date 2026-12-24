-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- Settings edited in the console (README: Settings): one row per setting that differs from its default; a secret is
-- sealed (AES-256-GCM, console.secrets.key-file) instead of stored. Every save raises the version, so the other
-- replicas notice within seconds and reload.

CREATE TABLE console_settings (
    key        text PRIMARY KEY,
    value      text,
    sealed     bytea,
    key_id     text,
    updated_at timestamptz NOT NULL,
    updated_by text NOT NULL,
    CHECK ((value IS NULL) <> (sealed IS NULL))
);

CREATE TABLE console_settings_version (
    id         int PRIMARY KEY CHECK (id = 1),
    version    bigint NOT NULL,
    changed_at timestamptz
);

INSERT INTO console_settings_version (id, version, changed_at) VALUES (1, 0, NULL);
