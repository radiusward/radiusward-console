/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** {@code /nas-clients} (ADR 0075): the file's entries, those of the database with their writes, and access points. */
final class FakeNasClients {

    private FakeNasClients() {}

    /** A NAS entry of the configuration database (ADR 0075): settings, the names of its secrets, version. */
    record NasRow(Map<String, String> settings, java.util.Set<String> secrets, long version) {}

    static final Map<String, NasRow> NAS = new ConcurrentHashMap<>();

    /** Every NAS write as it came: method, path, If-Match and body. */
    static final List<String> NAS_WRITES = new CopyOnWriteArrayList<>();

    /** The devices' queries and writes (ADR 0077), as "GET hotel state=new&q=dc" or "PUT hotel dca6329e11fe {...}". */
    static final List<String> DEVICE_CALLS = new CopyOnWriteArrayList<>();

    /** The file's entries: hotel and lobby-aps of harbour, core of default. */
    static String fileEntries() {
        // what each sent since start (ADR 0075): core lately, hotel three hours ago (silent)
        return "{\"name\":\"core\",\"source\":\"file\",\"virtualServer\":\"default\",\"applied\":true,"
                + "\"activity\":{\"access\":120,\"accounting\":300,\"accepted\":100,\"rejected\":20,\"lastSeen\":"
                + FakeServerApi.q(java.time.Instant.now().minusSeconds(30).toString()) + ",\"lastFrom\":\"10.8.0.12\"},"
                + "\"settings\":{\"address\":\"10.8.0.0/24\"},\"secrets\":[\"secret\"]},"
                + "{\"name\":\"hotel\",\"source\":\"file\",\"virtualServer\":\"harbour\",\"applied\":true,"
                + "\"activity\":{\"access\":5,\"accounting\":0,\"accepted\":5,\"rejected\":0,\"lastSeen\":"
                + FakeServerApi.q(java.time.Instant.now().minusSeconds(3 * 3600).toString()) + "},"
                + "\"settings\":{\"address\":\"81.2.69.160/29\",\"identity\":\"called-station-id\","
                + "\"virtual-server\":\"harbour\"},\"secrets\":[\"secret\"]}";
    }

    static String nasEntry(String name, NasRow r) {
        StringBuilder settings = new StringBuilder();
        r.settings().forEach((k, v) -> settings.append(settings.isEmpty() ? "" : ",").append(FakeServerApi.q(k)).append(':').append(FakeServerApi.q(v)));
        StringBuilder secrets = new StringBuilder();
        new java.util.TreeSet<>(r.secrets()).forEach(k -> secrets.append(secrets.isEmpty() ? "" : ",").append(FakeServerApi.q(k)));
        return "{\"name\":" + FakeServerApi.q(name) + ",\"source\":\"database\",\"virtualServer\":"
                + FakeServerApi.q(r.settings().getOrDefault("virtual-server", "default")) + ",\"version\":" + r.version()
                + ",\"applied\":true,\"activity\":{\"access\":0,\"accounting\":0,\"accepted\":0,\"rejected\":0"
                + (name.startsWith("busy") ? ",\"lastSeen\":" + FakeServerApi.q(java.time.Instant.now().minusSeconds(60).toString())
                        : "") + "},"
                + "\"settings\":{" + settings + "},\"secrets\":[" + secrets + "]}"; // never heard from
    }

    /**
     * {@code /nas-clients/{name}/devices} (ADR 0077) for hotel, harbour's catch-all of access points: one of each
     * state, a silent one, one never heard from, guests, and a rotation under way; filtered by state as the servers do.
     * Writes are recorded; the name "refused-name" is refused as the servers refuse a name (422).
     */
    static void devices(HttpExchange exchange, String method, String entry, String mac) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String query = exchange.getRequestURI().getQuery();
        DEVICE_CALLS.add(method + " " + entry + " " + (mac != null ? mac + " " : "") + (method.equals("GET")
                ? (query == null ? "" : query) : body));
        if (!entry.equals("hotel")) {
            FakeServerApi.respond(exchange, 409, "{\"error\":\"" + entry + " does not tell its devices apart by MAC: its identity has"
                    + " no called-station-id\"}");
            return;
        }
        if (!method.equals("GET")) {
            if (body.contains("refused-name")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"a name of at most 64 characters, without"
                        + " control characters\"}]");
            } else if (method.equals("DELETE")) {
                if ("ffffffffffff".equals(mac)) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such device registered or blocked\"}");
                } else {
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                }
            } else {
                FakeServerApi.respond(exchange, 200, "{\"nas\":\"hotel\",\"devices\":[]}");
            }
            return;
        }
        String state = query != null && query.contains("state=") ? query.replaceAll(".*state=([a-z]+).*", "$1") : "";
        java.time.Instant now = java.time.Instant.now();
        List<String[]> all = List.of( // mac, state, name, seconds ago (-1 never), guests, secret, refused
                new String[] {"a4:83:e7:00:11:22", "registered", "lobby-ap-1", "2", "214", "previous", "0"},
                new String[] {"f0:9f:c2:41:7a:03", "registered", "cafe-ap", "60", "96", "current", "0"},
                new String[] {"dc:a6:32:9e:11:fe", "new", "", "180", "2", "", "0"},
                new String[] {"b8:27:eb:5c:02:aa", "blocked", "old-ap", Integer.toString(5 * 86_400), "0", "", "40"},
                new String[] {"18:e8:29:5d:0b:41", "registered", "terrace-ap", "-1", "", "", "0"});
        StringBuilder out = new StringBuilder();
        for (String[] d : all) {
            long ago = Long.parseLong(d[3]);
            boolean silent = ago > 3600;
            if (!state.isEmpty() && !state.equals(d[1]) && !(state.equals("silent") && silent)) {
                continue;
            }
            out.append(out.isEmpty() ? "" : ",").append("{\"mac\":").append(FakeServerApi.q(d[0])).append(",\"state\":")
                    .append(FakeServerApi.q(d[1])).append(",\"name\":").append(FakeServerApi.q(d[2]));
            if (ago >= 0) {
                out.append(",\"firstSeen\":").append(FakeServerApi.q(now.minusSeconds(ago + 86_400).toString()))
                        .append(",\"lastSeen\":").append(FakeServerApi.q(now.minusSeconds(ago).toString()))
                        .append(",\"lastFrom\":\"81.2.69.161\",\"access\":30,\"accounting\":90,\"accepted\":29,")
                        .append("\"rejected\":1,\"refused\":").append(d[6]).append(",\"guests\":").append(d[4]);
                if (!d[5].isEmpty()) {
                    out.append(",\"secret\":").append(FakeServerApi.q(d[5]));
                }
            }
            out.append("}");
        }
        FakeServerApi.respond(exchange, 200, "{\"nas\":\"hotel\",\"unknown\":\"allow\",\"devices\":[" + out + "],"
                + "\"counts\":{\"blocked\":1,\"new\":1,\"registered\":3,\"silent\":1},\"max\":4096,"
                + "\"notListed\":0,\"rotation\":{\"since\":" + FakeServerApi.q(now.minusSeconds(600).toString()) + ",\"until\":"
                + FakeServerApi.q(now.plusSeconds(86_000).toString()) + "}}");
    }

    /** {@code /nas-clients} as ADR 0075 has it, refusing an address that is not one (422) and a stale version (412). */
    static void nas(HttpExchange exchange) throws IOException {
        if (!("Bearer " + FakeServerApi.TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            FakeServerApi.respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String[] parts = path.split("/");
        String name = parts.length > 2 ? parts[2] : null;
        if (parts.length > 3 && parts[3].equals("devices")) {
            devices(exchange, method, name, parts.length > 4 ? parts[4] : null);
            return;
        }
        if (method.equals("GET")) {
            if (name == null) {
                String query = exchange.getRequestURI().getQuery();
                String only = query != null && query.startsWith("virtual-server=") ? query.substring(15) : null;
                StringBuilder all = new StringBuilder();
                for (String e : fileEntries().split("(?<=\\]\\}),")) {
                    if (only == null || e.contains("\"virtualServer\":\"" + only + "\"")) {
                        all.append(all.isEmpty() ? "" : ",").append(e);
                    }
                }
                new TreeMap<>(NAS).forEach((n, r) -> {
                    if (only == null || only.equals(r.settings().getOrDefault("virtual-server", "default"))) {
                        all.append(all.isEmpty() ? "" : ",").append(nasEntry(n, r));
                    }
                });
                FakeServerApi.respond(exchange, 200, "{\"nasClients\":[" + all + "]}");
            } else if (name.equals("_unknown")) { // ADR 0075: senders that are no entry
                FakeServerApi.respond(exchange, 200, "{\"unknown\":[{\"address\":\"10.0.6.33\",\"virtualServer\":\"harbour\","
                        + "\"kind\":\"Access-Request\",\"requests\":11,\"lastSeen\":"
                        + FakeServerApi.q(java.time.Instant.now().minusSeconds(120).toString()) + ",\"nasIdentifier\":\"access-sw-15\"},"
                        + "{\"address\":\"198.51.100.77\",\"virtualServer\":\"default\",\"kind\":\"Accounting-Request\","
                        + "\"requests\":2,\"lastSeen\":" + FakeServerApi.q(java.time.Instant.now().minusSeconds(2460).toString())
                        + ",\"nasIdentifier\":\"\"}],\"unknownIpv6\":3}");
            } else if (NAS.containsKey(name)) {
                FakeServerApi.respond(exchange, 200, nasEntry(name, NAS.get(name)));
            } else if (name.equals("hotel")) {
                FakeServerApi.respond(exchange, 200, fileEntries().substring(fileEntries().indexOf("{\"name\":\"hotel\"")));
            } else {
                FakeServerApi.respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
            }
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
        NAS_WRITES.add(method + " " + path + " " + ifMatch + " " + body);
        if ("mute".equals(name)) { // the servers stop answering
            exchange.close();
            return;
        }
        Map<String, String> settings = FakeServerApi.settings(body);
        String generate = FakeServerApi.field(body, "generate");
        java.util.Set<String> made = new java.util.TreeSet<>();
        if (generate != null) {
            for (String k : generate.split(",")) {
                if (!k.isBlank()) {
                    made.add(k.trim());
                }
            }
        }
        if ((method.equals("POST") || method.equals("PUT")) && "nope".equals(settings.get("address"))) {
            FakeServerApi.respond(exchange, 422, "[{\"field\":\"address\",\"message\":\"expected an IPv4 address or CIDR range\"}]");
            return;
        }
        switch (method) {
            case "POST" -> {
                String n = FakeServerApi.field(body, "name");
                if (NAS.containsKey(n) || n.equals("hotel") || n.equals("core")) {
                    FakeServerApi.respond(exchange, 409, "{\"error\":\"NAS entry " + n + " exists already\"}");
                    return;
                }
                long v = FakeServerApi.VERSIONS.incrementAndGet();
                NAS.put(n, new NasRow(settings, made, v));
                FakeServerApi.respond(exchange, 201, written(n, v, made));
            }
            case "PUT" -> {
                NasRow r = NAS.get(name);
                if (r == null) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch)) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    java.util.Set<String> secrets = new java.util.TreeSet<>(r.secrets());
                    secrets.addAll(made);
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([a-z.]+)\":null").matcher(body);
                    while (m.find()) {
                        secrets.remove(m.group(1));
                    }
                    long v = FakeServerApi.VERSIONS.incrementAndGet();
                    NAS.put(name, new NasRow(settings, secrets, v));
                    FakeServerApi.respond(exchange, 200, written(name, v, made));
                }
            }
            case "DELETE" -> {
                NasRow r = NAS.get(name);
                if (r == null) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch)) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    NAS.remove(name);
                    FakeServerApi.respond(exchange, 204, "");
                }
            }
            default -> FakeServerApi.respond(exchange, 405, "{\"error\":\"method\"}");
        }
    }

    /** The secret the fake makes for {@code key}. */
    static String made(String key) {
        return key.equals("secret") ? "nas-secret-0123456789abcdefghij" : "tacacs-key-0123456789abcdefghij";
    }

    static String written(String name, long version, java.util.Set<String> made) {
        StringBuilder secrets = new StringBuilder();
        made.forEach(k -> secrets.append(secrets.isEmpty() ? "" : ",").append(FakeServerApi.q(k)).append(':').append(FakeServerApi.q(made(k))));
        return "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + version
                + (made.isEmpty() ? "" : ",\"secrets\":{" + secrets + "}") + (name.startsWith("busy") ? ",\"applied\":false,\"refused\":\"another entry has this address\"}" : ",\"applied\":true}");
    }
}
