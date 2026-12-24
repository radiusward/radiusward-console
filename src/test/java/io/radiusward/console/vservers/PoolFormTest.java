/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a pool gives, where it meets others, and its changes in words. */
class PoolFormTest {

    @Test
    void addressesAreCountedOnceAndNetworksLeaveOutTheirEnds() {
        assertEquals(6, PoolForm.count("10.0.9.90-10.0.9.95"));
        assertEquals(14, PoolForm.count("10.98.1.0/28"), "network and broadcast left out");
        assertEquals(11, PoolForm.count("10.70.0.10-10.70.0.15, 10.70.0.14-10.70.0.20"), "an overlap once");
        assertEquals(1, PoolForm.count("10.1.1.1"));
        assertEquals(256, PoolForm.range("10.8.0.0/24", false)[1] - PoolForm.range("10.8.0.0/24", false)[0] + 1,
                "a NAS client's network is all of it");
        assertNull(PoolForm.range("rad.example", false), "a name is no range");
    }

    @Test
    void theFirstSharedAddressIsNamed() {
        List<long[]> pool = PoolForm.ranges("10.0.9.90-10.0.9.95");
        assertEquals("10.0.9.92", PoolForm.overlap(pool, List.of(PoolForm.range("10.0.9.92", false))));
        assertEquals("10.0.9.90", PoolForm.overlap(pool, List.of(PoolForm.range("10.0.9.0/24", false))));
        assertNull(PoolForm.overlap(pool, List.of(PoolForm.range("10.0.9.96", false))), "next to it is no conflict");
    }

    @Test
    void changesAreInTheFormsWords() {
        PoolForm was = new PoolForm("rv", "p", "ipv4", "10.0.0.1-10.0.0.9", "", "", "", "5m", "reject");
        PoolForm now = new PoolForm("rv", "p", "ipv4", "10.0.0.1-10.0.0.9", "", "", "", "5m", "accept");
        assertEquals(Map.of("when empty", "refuse the login → accept it without an address"),
                PoolForm.changes(was, now));
        assertEquals(Map.of(), PoolForm.changes(was, was), "nothing changed: nothing said");
    }
}
