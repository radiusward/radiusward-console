/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SsoHostTest {

    @Test
    void signOnStartsOnTheConsolesOwnAddress() {
        assertEquals("http://localhost:8080/login/sso", SsoHost.target("http://localhost:8080/", "http", "127.0.0.1:8080", "/login/sso").toString());
        assertEquals("https://console.example.org/login/sso/test",
                SsoHost.target("https://console.example.org", "http", "10.0.0.5:8080", "/login/sso/test").toString());
        assertNull(SsoHost.target("http://localhost:8080", "http", "localhost:8080", "/login/sso"), "already there");
        assertNull(SsoHost.target("", "http", "127.0.0.1:8080", "/login/sso"), "no address set: as it came");
    }
}
