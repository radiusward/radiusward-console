/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Only the console's own pages are opened after signing in. */
class ReturnToTest {

    @Test
    void onlyTheConsolesOwnPages() {
        assertTrue(ReturnTo.page("/vservers"));
        assertTrue(ReturnTo.page("/vservers/harbour/nas?done=sw-1"));
        assertTrue(ReturnTo.page("/audit?kind=change&who=ada"));
        for (String no : new String[] {null, "", "/", "//evil.example/x", "/\\\\evil.example", "https://evil.example",
                "/login", "/login/code", "/logout", "/setup", "/reset/abc", "/static/console.css", "/q/health",
                "/vservers/../login", "/vservers\\r\\nSet-Cookie:x", "/x y", "vservers"}) {
            assertFalse(ReturnTo.page(no), String.valueOf(no));
        }
    }
}
