-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- The Operators tab: who made and who deleted an operator (deleted ones stay restorable for 30 days, then are purged),
-- and when a session last confirmed its password (dangerous actions ask again after 5 minutes).

ALTER TABLE console_users
    ADD COLUMN created_by text,
    ADD COLUMN deleted_at timestamptz,
    ADD COLUMN deleted_by text;

ALTER TABLE console_sessions
    ADD COLUMN step_up_at timestamptz;
