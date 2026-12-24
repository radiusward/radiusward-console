-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- Fast "contains" search in the audit log: a trigram index (pg_trgm, part of PostgreSQL; a trusted extension since
-- PostgreSQL 13, so the console's own user can create it) over the text the search box looks in. Measured on 2 million
-- entries: a search drops from 0.6–1.6 s to under 70 ms. The query must use exactly this expression.

CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;

CREATE INDEX console_audit_search ON console_audit USING gin (
    (sentence || ' ' || coalesce(actor, '') || ' ' || coalesce(object_id, '') || ' ' || coalesce(host(actor_address), ''))
    public.gin_trgm_ops);
