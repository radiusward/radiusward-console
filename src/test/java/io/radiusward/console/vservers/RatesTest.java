/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** A virtual server's requests per second by purpose, from its ports' own counts. */
class RatesTest {

    private static VirtualServers.Port port(String socket, String transport, double perSecond) {
        return new VirtualServers.Port(socket, transport, 1812, "listening", 0, perSecond, null, 0, List.of());
    }

    @Test
    void authenticationAndAccountingApartTheOthersOnTheirOwn() {
        assertEquals("128 authentication/s · 284 accounting/s", VirtualServers.rates(List.of(
                port("auth", "udp", 120), port("auth", "tcp", 8), port("accounting", "udp", 284))),
                "UDP and TCP together");
        assertEquals("0.0 authentication/s · 12 accounting/s · 3.5 RadSec/s · 1.0 TACACS+/s",
                VirtualServers.rates(List.of(port("auth", "udp", 0), port("accounting", "udp", 12),
                        port("radsec", "tls", 3.5), port("dtls", "dtls", 0), port("tacacs", "tls", 0.6),
                        port("tacacs", "plain", 0.4))),
                "a purpose with none left out, but authentication and accounting always said");
        assertEquals("", VirtualServers.rates(List.of(port("auth", "udp", Double.NaN))), "before a second reading");
        assertEquals("0.0 authentication/s · 5.0 accounting/s", VirtualServers.rates(List.of(
                port("auth", "udp", Double.NaN), port("accounting", "udp", 5))), "a port not read twice yet");
    }
}
