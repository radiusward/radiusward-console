-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- The time zone an operator sees times in (an IANA name such as Europe/Berlin). NULL: the browser's zone, else the
-- console's default (console.time-zone). Times themselves are stored as timestamptz, absolute (UTC) moments.

ALTER TABLE console_users ADD COLUMN time_zone text;
