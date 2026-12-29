/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ListPlaceTest {

    @Test
    void anAddressOfAnyLengthIsReadOrRefused() {
        assertEquals("anna", ListPlace.of("&q=anna&sort=name").q());
        assertEquals(ListPlace.START, ListPlace.of("&q=anna&next=//elsewhere.example"));
        assertEquals("a", ListPlace.of("&q=a".repeat(100_000)).q(), "a long one overflowed the stack");
        assertEquals(ListPlace.START, ListPlace.of("&q=a".repeat(100_000) + "/"));
    }
}
