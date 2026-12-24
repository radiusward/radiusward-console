/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SsoTenantsTest {

    @Test
    void aDottedClaimIsAClaimInsideAClaimForQuarkus() {
        assertEquals("realm_access/roles", SsoTenants.claimPath("realm_access.roles"), "Keycloak's realm roles");
        assertEquals("realm_access/roles", SsoTenants.claimPath(" realm_access/roles "), "already in Quarkus' form");
        assertEquals("groups", SsoTenants.claimPath("groups"));
    }
}
