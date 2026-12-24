-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- Audit details keep the order they were written in (an export lists its filters as the screen does). jsonb re-sorts
-- object keys; json stores the text as written. The details are only shown, never queried, so nothing needs jsonb.

ALTER TABLE console_audit ALTER COLUMN details TYPE json USING details::json;
