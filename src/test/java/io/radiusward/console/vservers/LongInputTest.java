/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.WebAddress;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Text of any length is checked at once. Each of these took many seconds for 100,000 characters, when a pattern tried
 * every start again; a form takes 2 MB.
 */
class LongInputTest {

    private static final int LONG = 200_000;
    private static final String SPACES = " ".repeat(LONG);
    private static final String COLONS = ":".repeat(LONG);
    private static final String DIGITS = "1".repeat(LONG);

    @Test
    void theGroupsOfAUser() {
        atOnce(() -> assertEquals("a" + SPACES + "b", user("a" + SPACES + "b", "").groups()));
        assertEquals("staff, lab", user(" staff ,, lab,", "").groups());
    }

    @Test
    void whatAUserIsSent() {
        atOnce(() -> assertEquals("", UserGets.of(user("", "Class" + SPACES + "x"), List.of()).vlanText()));
        atOnce(() -> assertEquals("a" + SPACES + "b",
                UserGets.of(user("", "Class = a" + SPACES + "b"), List.of()).lines().getLast().text()
                        .substring("Class = ".length())));
    }

    @Test
    void addressesAndRanges() {
        atOnce(() -> assertFalse(Sessions.looksLikeRange(COLONS + "x")));
        atOnce(() -> assertFalse(AccountingRecords.isAddress(COLONS + "x")));
        atOnce(() -> assertNull(PoolForm.range("10.0.0.1" + SPACES + "x", false)));
        assertTrue(Sessions.looksLikeRange("2001:db8::/48"));
        assertTrue(AccountingRecords.isAddress("::ffff:10.0.0.1"));
        assertEquals(5, PoolForm.range("10.0.0.1 - 10.0.0.6", false)[1] - PoolForm.range("10.0.0.1 - 10.0.0.6", false)[0]);
    }

    @Test
    void theSecondsOfAReply() {
        atOnce(() -> assertEquals(DIGITS, Login.readable(DIGITS)));
        assertEquals("VLAN 130 · Session-Timeout 8 h", Login.readable("VLAN 130 · Session-Timeout 28800 s"));
        assertEquals(DIGITS + " s", Login.readable(DIGITS + " s"), "no number of seconds: as it is");
    }

    @Test
    void namesAndAddressesOfServers() {
        atOnce(() -> assertEquals("a", RealmForm.idOf("." + "-".repeat(LONG) + "a" + ".".repeat(LONG))));
        String slashes = "/".repeat(LONG);
        atOnce(() -> assertEquals("h" + slashes + "b", WebAddress.withoutEndSlashes("h" + slashes + "b")));
        assertEquals("https://id.example", WebAddress.withoutEndSlashes("https://id.example//"));
        assertEquals("", WebAddress.withoutEndSlashes("/"));
    }

    @Test
    void aList() {
        assertEquals(List.of(), Texts.list(null));
        assertEquals(List.of(), Texts.list(" , "));
        assertEquals(List.of("a b", "c"), Texts.list("a b ,\tc"));
    }

    private static UserForm user(String groups, String replies) {
        return new UserForm("anna", "", groups, "password", "peap", "", true, false, "", "", "", "", replies);
    }

    private static void atOnce(Executable check) {
        assertTimeoutPreemptively(Duration.ofSeconds(3), check);
    }
}
