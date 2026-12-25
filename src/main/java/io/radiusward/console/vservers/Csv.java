/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Comma-separated values as RFC 4180 has them (a header row; fields in double quotes may hold commas, line breaks and
 * doubled quotes), for Import CSV. A UTF-8 byte order mark at the start is skipped.
 */
final class Csv {

    /** A row by its header's names, with the line it starts on. */
    record Row(int line, Map<String, String> fields) {}

    /** The rows read, or why the text is not CSV. */
    record Read(List<String> header, List<Row> rows, String problem) {}

    private Csv() {}

    static Read read(String text) {
        String t = text == null ? "" : text.startsWith("\uFEFF") ? text.substring(1) : text;
        List<List<String>> records = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        int line = 1;
        int start = 1;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < t.length() && t.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    if (c == '\n') {
                        line++;
                    }
                    field.append(c);
                }
                continue;
            }
            if (c == '"' && field.isEmpty()) {
                quoted = true;
                any = true;
            } else if (c == ',') {
                record.add(field.toString());
                field.setLength(0);
                any = true;
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') {
                    i++;
                }
                if (any || !field.isEmpty()) {
                    record.add(field.toString());
                    records.add(record);
                    lines.add(start);
                }
                record = new ArrayList<>();
                field.setLength(0);
                any = false;
                line++;
                start = line;
            } else {
                field.append(c);
                any = true;
            }
        }
        if (quoted) {
            return new Read(List.of(), List.of(), "a quote opened on line " + start + " is never closed");
        }
        if (any || !field.isEmpty()) {
            record.add(field.toString());
            records.add(record);
            lines.add(start);
        }
        if (records.isEmpty()) {
            return new Read(List.of(), List.of(), "nothing to read: a header row and one row a user");
        }
        List<String> header = records.getFirst().stream().map(h -> h.strip().toLowerCase(java.util.Locale.ROOT)).toList();
        List<Row> rows = new ArrayList<>();
        for (int r = 1; r < records.size(); r++) {
            List<String> values = records.get(r);
            if (values.size() == 1 && values.getFirst().isBlank()) {
                continue;
            }
            if (values.size() > header.size()) {
                return new Read(header, List.of(), "line " + lines.get(r) + " has " + values.size() + " fields, the"
                        + " header " + header.size());
            }
            Map<String, String> fields = new LinkedHashMap<>();
            for (int k = 0; k < header.size(); k++) {
                fields.put(header.get(k), k < values.size() ? values.get(k).strip() : "");
            }
            rows.add(new Row(lines.get(r), fields));
        }
        return new Read(header, List.copyOf(rows), null);
    }
}
