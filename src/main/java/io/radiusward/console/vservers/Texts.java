/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonArray;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small conversions the pages share: typed values, links and the servers' JSON. */
final class Texts {

    private Texts() {}

    /** A typed value without the spaces around it; empty when it was not sent. */
    static String strip(String s) {
        return s == null ? "" : s.strip();
    }

    /** A comma-separated list's parts, without the spaces around them and without empty ones. */
    static List<String> list(String s) {
        return s == null ? List.of() : Arrays.stream(s.split(",")).map(String::strip).filter(p -> !p.isEmpty()).toList();
    }

    /** {@code s} for a link's query. */
    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** Sets {@code key} unless {@code value} is empty. */
    static void put(Map<String, String> out, String key, String value) {
        if (!value.isEmpty()) {
            out.put(key, value);
        }
    }

    /** {@code keep} in its order, without {@code key}. */
    static Map<String, String> without(Map<String, String> keep, String key) {
        Map<String, String> m = new LinkedHashMap<>(keep);
        m.remove(key);
        return m;
    }

    /** A date and time field's value in the console's time zone; {@code null} when empty or not one. */
    static Instant local(String s) {
        try {
            return s == null || s.isBlank() ? null : LocalDateTime.parse(s).atZone(Times.zone()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A JSON array's values as text; none when it is missing. */
    static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            a.forEach(x -> out.add(String.valueOf(x)));
        }
        return List.copyOf(out);
    }

    /** Where a TACACS+ user came from: address and port, or the one that is known. */
    static String from(String address, String port) {
        String a = address == null ? "" : address;
        return port == null || port.isEmpty() ? a : a.isEmpty() ? port : a + " · " + port;
    }
}
