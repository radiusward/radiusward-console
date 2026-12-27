/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PoolCheckTest {

    @Test
    void aPoolMissingAnywhereTheStoreIsAskedIsSaid() {
        Map<String, List<String>> pools = Map.of("vpn", List.of("a", "b", "c", "d", "e"), "one", List.of("a"));
        List<String> asks = List.of("a", "b", "c", "d", "e");
        assertEquals(List.of(), PoolCheck.warnings(List.of("vpn"), asks, pools));
        assertEquals(List.of("Address pool nope does not exist: every login that names it is refused."),
                PoolCheck.warnings(List.of("nope"), asks, pools));
        assertEquals(List.of("Address pool one is not on 4 of the 5 virtual servers that ask this store: logins that"
                + " name it are refused there."), PoolCheck.warnings(List.of("one"), asks, pools));
        assertEquals(List.of("Address pool one is not on b: logins that name it are refused there."),
                PoolCheck.warnings(List.of("one"), List.of("a", "b"), pools));
    }
}
