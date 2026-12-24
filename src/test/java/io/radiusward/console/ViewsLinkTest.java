/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ViewsLinkTest {

    @Test
    void onlyParametersWithAValueAreKeptAndEncoded() {
        assertEquals("/team", Views.link("/team", "role", "", "status", null));
        assertEquals("/team?selected=otto", Views.link("/team", "selected", "otto", "role", "", "status", null));
        assertEquals("/team?role=admin&status=locked", Views.link("/team", "role", "admin", "status", "locked"));
        assertEquals("/audit?q=a+%26+b", Views.link("/audit", "q", "a & b"));
    }
}
