/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where in the Users or Devices list someone is: its search, filters, order and page, as its addresses carry them. A
 * panel's forms and the pages they lead to take it along ({@code back}) and return there.
 */
public record ListPlace(String q, String group, String show, String sort, String after) {

    static final ListPlace START = new ListPlace("", "", "", "", "");

    private static final Pattern QUERY = Pattern.compile("(?:&(?:q|group|show|sort|after)=[A-Za-z0-9%+._*-]*+)*+");

    /** From {@code &q=…&after=…}; anything else in it (another page's address) and it is the list's start. */
    static ListPlace of(String query) {
        if (query == null || !QUERY.matcher(query).matches()) {
            return START;
        }
        Map<String, String> p = new HashMap<>();
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                try {
                    p.put(part.substring(0, eq), URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
                } catch (IllegalArgumentException e) { // a % that starts no escape
                    return START;
                }
            }
        }
        return new ListPlace(p.getOrDefault("q", ""), p.getOrDefault("group", ""), p.getOrDefault("show", ""),
                p.getOrDefault("sort", ""), p.getOrDefault("after", ""));
    }

    /** {@code &q=…&after=…}, to follow the store in an address; empty at the start. */
    String query() {
        return part("q", q) + part("group", group) + part("show", show) + part("sort", sort) + part("after", after);
    }

    /** As one parameter of a page that returns here: {@code &back=…}, or empty. */
    String param() {
        return part("back", query());
    }

    private static String part(String name, String value) {
        return value.isEmpty() ? "" : "&" + name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * Which rows a page shows, and the page before it. {@code text}: "51–100 of 120"; {@code before}: what the page
     * before starts after, empty for the first page, {@code null} when it is not known or there is none.
     */
    public record Pages(String text, String before, boolean first) {

        /**
         * @param known the list's names in its order, from the start, as far as they were read
         * @param after what this page starts after, or {@code null}: the first page
         */
        static Pages of(List<String> known, String after, int shown, long total, int size) {
            int start = after == null ? 0 : known.indexOf(after) + 1;
            boolean placed = after == null || start > 0; // else beyond those read, or deleted meanwhile
            String text = placed && shown > 0 && shown < total
                    ? grouped(start + 1L) + "–" + grouped(start + (long) shown) + " of " + grouped(total)
                    : grouped(shown) + " of " + grouped(total);
            String before = after == null || !placed ? null : start <= size ? "" : known.get(start - size - 1);
            return new Pages(text, before, after != null && (before == null || !before.isEmpty()));
        }

        private static String grouped(long n) {
            return io.radiusward.console.Numbers.grouped(n);
        }
    }
}
