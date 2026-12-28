/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.vertx.core.json.JsonArray;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TextsTest {

    @Test
    void typedValues() {
        assertEquals("", Texts.strip(null));
        assertEquals("a b", Texts.strip(" \ta b\n"));
        assertEquals("a%26b+%C3%A9", Texts.enc("a&b é"));
    }

    @Test
    void onlyAValueIsPutAndTheMapGivenIsNotChanged() {
        Map<String, String> m = new LinkedHashMap<>();
        Texts.put(m, "none", "");
        Texts.put(m, "q", "x");
        Texts.put(m, "vs", "default");
        assertEquals("{q=x, vs=default}", m.toString());
        assertEquals("{vs=default}", Texts.without(m, "q").toString());
        assertEquals("{q=x, vs=default}", Texts.without(m, "gone").toString());
        assertEquals(2, m.size());
    }

    @Test
    void aTimeFieldIsReadInTheConsolesZone() {
        assertEquals(LocalDateTime.of(2026, 12, 28, 9, 30).atZone(Times.zone()).toInstant(),
                Texts.local("2026-12-28T09:30"));
        for (String none : new String[] {null, "", " ", "yesterday", "2026-12-28"}) {
            assertNull(Texts.local(none), none);
        }
    }

    @Test
    void theServersArrays() {
        assertEquals(List.of(), Texts.strings(null));
        assertEquals(List.of("a", "7"), Texts.strings(new JsonArray().add("a").add(7)));
    }

    @Test
    void addressAndPortOrTheOneThatIsKnown() {
        assertEquals("10.0.0.9 · tty1", Texts.from("10.0.0.9", "tty1"));
        assertEquals("10.0.0.9", Texts.from("10.0.0.9", ""));
        assertEquals("tty1", Texts.from(null, "tty1"));
        assertEquals("", Texts.from(null, null));
    }

    @Test
    void theStoreAPageShows() {
        Users.Stores none = new Users.Stores(List.of(), null);
        assertNull(none.chosen("staff"));
    }
}
