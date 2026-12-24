-- Copyright 2026 The radiusward Authors
-- SPDX-License-Identifier: Apache-2.0
--
-- Team members from Keycloak (or another OpenID Connect provider): the provider's subject ("sub") of the person the
-- row belongs to. Such a member signs in only through the provider, never with a console password.

ALTER TABLE console_users ADD COLUMN sso_subject text UNIQUE CHECK (sso_subject IS NULL OR length(sso_subject) <= 255);
