/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A virtual server's ports in a line ({@code UDP 21812, 21813 · TCP 22083}); the firewall rules and tests per transport
 * are {@link Reach}'s.
 */
public final class Snippets {

    private Snippets() {}

    /** The ports it listens on, UDP first, as {@code UDP 21812, 21813 · TCP 22083}. */
    public static String ports(VirtualServers.VirtualServer v) {
        String udp = v.current().stream().filter(p -> !p.tcp()).map(VirtualServers.Port::port).sorted()
                .map(String::valueOf).collect(Collectors.joining(", "));
        String tcp = v.current().stream().filter(VirtualServers.Port::tcp).map(VirtualServers.Port::port).sorted()
                .map(String::valueOf).collect(Collectors.joining(", "));
        List<String> parts = new ArrayList<>();
        if (!udp.isEmpty()) {
            parts.add("UDP " + udp);
        }
        if (!tcp.isEmpty()) {
            parts.add("TCP " + tcp);
        }
        return String.join(" · ", parts);
    }
}
