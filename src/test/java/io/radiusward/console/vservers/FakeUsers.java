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
import java.util.concurrent.CopyOnWriteArrayList;

/** {@code /users} (ADR 0083): the people, devices and groups of the SQL store, and a directory's people. */
final class FakeUsers {

    private FakeUsers() {}

    /** The users of the writable store "staff" (ADR 0083), by name, as the API shows them; tests add and remove. */
    /** The queries of the lists read. */
    static final java.util.List<String> LISTS = new java.util.concurrent.CopyOnWriteArrayList<>();

    static final Map<String, io.vertx.core.json.JsonObject> USERS = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** Each write to /users: method, path, If-Match and body. */
    static final List<String> USER_WRITES = new CopyOnWriteArrayList<>();

    /** The password the fake generates. */
    static final String GENERATED = "Gen7-Pass-Word-Abcd";

    /** The user whose write is not answered, is refused, or whose store is down; none by default. */
    static final java.util.concurrent.atomic.AtomicReference<String> SILENT = new java.util.concurrent.atomic.AtomicReference<>();

    static final java.util.concurrent.atomic.AtomicReference<String> REFUSED = new java.util.concurrent.atomic.AtomicReference<>();

    static final java.util.concurrent.atomic.AtomicReference<String> STORE_DOWN = new java.util.concurrent.atomic.AtomicReference<>();

    /** Paths (with {@code ?after}: their later pages) answered as given, {@code 503 {"error":…}}, or not at all when empty; none by default. */
    static final Map<String, String> BROKEN = new java.util.concurrent.ConcurrentHashMap<>();

    static void users(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String broken = BROKEN.get(path + (String.valueOf(exchange.getRequestURI().getQuery()).contains("after=")
                ? "?after" : ""));
        if (broken != null) { // "503 {…}": that answer; empty: none
            if (broken.isEmpty()) {
                exchange.close();
            } else {
                FakeServerApi.respond(exchange, Integer.parseInt(broken.substring(0, 3)), broken.substring(3).strip());
            }
            return;
        }
        if (path.equals("/users/stores")) {
            FakeServerApi.respond(exchange, 200, "{\"stores\":[{\"id\":\"staff\",\"name\":\"staff\",\"writable\":true,"
                    + "\"directory\":false,\"virtualServers\":[\"default\",\"harbour\"]}"
                    + (WITH_DIRECTORY.get() ? ",{\"id\":\"ad\",\"name\":\"ad\",\"writable\":false,\"directory\":true,"
                            + "\"blockIn\":\"staff\",\"virtualServers\":[\"default\"]}" : "") + "]}");
            return;
        }
        if (path.startsWith("/users/directory/ad")) {
            io.vertx.core.json.JsonArray all = new io.vertx.core.json.JsonArray()
                    .add(new io.vertx.core.json.JsonObject().put("name", "c.dupont").put("fullName", "Claire Dupont")
                            .put("principal", "c.dupont@example.org").put("dn", "CN=Claire Dupont,OU=Staff,DC=example,DC=org")
                            .put("groups", "Staff, VPN Users").put("enabled", true))
                    .add(new io.vertx.core.json.JsonObject().put("name", "s.okafor").put("fullName", "Sade Okafor")
                            .put("principal", "s.okafor@example.org").put("dn", "CN=Sade Okafor,OU=Staff,DC=example,DC=org")
                            .put("groups", "VPN Users").put("enabled", false))
                    .add(new io.vertx.core.json.JsonObject().put("name", "krbtgt").put("dn", "CN=krbtgt,DC=example,DC=org")
                            .put("groups", "").put("enabled", false));
            if (path.equals("/users/directory/ad")) {
                FakeServerApi.respond(exchange, 200, new io.vertx.core.json.JsonObject().put("more", false).put("users", all).encode());
                return;
            }
            String who = path.substring("/users/directory/ad/".length());
            for (int i = 0; i < all.size(); i++) {
                if (all.getJsonObject(i).getString("name").equals(who)) {
                    FakeServerApi.respond(exchange, 200, all.getJsonObject(i).encode());
                    return;
                }
            }
            FakeServerApi.respond(exchange, 404, "{\"error\":\"no user\"}");
            return;
        }
        if (path.equals("/users/stores/staff/groups")) {
            io.vertx.core.json.JsonArray g = new io.vertx.core.json.JsonArray();
            USERS.values().stream().flatMap(u -> java.util.Arrays.stream(u.getString("groups", "").split(",\\s*")))
                    .filter(x -> !x.isBlank()).distinct().sorted().forEach(g::add);
            FakeServerApi.respond(exchange, 200, new io.vertx.core.json.JsonObject().put("groups", g).encode());
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String match = exchange.getRequestHeaders().getFirst("If-Match");
        if (!method.equals("GET")) {
            USER_WRITES.add(method + " " + path + " " + match + " " + body);
        }
        if (path.startsWith("/users/groups/staff")) {
            groups(exchange, path, method, body, match);
            return;
        }
        if (path.equals("/users/staff")) {
            if (method.equals("GET")) {
                Map<String, String> q = new java.util.HashMap<>();
                String raw = exchange.getRequestURI().getRawQuery();
                LISTS.add(String.valueOf(raw));
                for (String kv : (raw == null ? "" : raw).split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) {
                        q.put(kv.substring(0, eq), java.net.URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8));
                    }
                }
                String find = q.getOrDefault("q", "");
                String kind = q.getOrDefault("kind", "");
                io.vertx.core.json.JsonArray list = new io.vertx.core.json.JsonArray();
                USERS.values().stream().filter(u -> find.isEmpty() || u.getString("name").contains(find)
                        || u.getString("fullName", "").contains(find))
                        .filter(u -> kind.isEmpty() || kind.equals("devices") == (DeviceLog.hex(u.getString("name")) != null))
                        .sorted(java.util.Comparator.comparing(u -> u.getString("name"))).forEach(list::add);
                String after = q.getOrDefault("after", "");
                java.util.List<Object> left = list.stream().filter(u -> ((io.vertx.core.json.JsonObject) u).getString("name")
                        .compareTo(after) > 0).toList();
                java.util.List<Object> page = left.subList(0, Math.min(Integer.parseInt(q.getOrDefault("limit", "100")), left.size()));
                io.vertx.core.json.JsonObject answer = new io.vertx.core.json.JsonObject();
                if (!"false".equals(q.get("total"))) {
                    answer.put("total", list.size());
                }
                if (page.size() < left.size()) {
                    answer.put("next", ((io.vertx.core.json.JsonObject) page.getLast()).getString("name"));
                }
                FakeServerApi.respond(exchange, 200, answer.put("users", new io.vertx.core.json.JsonArray(page)).encode());
                return;
            }
            io.vertx.core.json.JsonObject u = new io.vertx.core.json.JsonObject(body);
            String name = u.getString("name", "");
            if ("mac".equals(u.getString("logsInWith"))) { // as the servers keep it, in the store's mac.format
                if (DeviceLog.hex(name) == null) {
                    FakeServerApi.respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"a MAC address, in any notation\"}]");
                    return;
                }
                name = DeviceLog.hex(name);
                u.put("name", name);
            }
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._@:+-]{0,252}")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"letters, digits and . _ @ : + -, at most 253\"}]");
                return;
            }
            if (!u.getString("simultaneousUse", "").matches("\\d*")) { // the fields first, as the servers do
                FakeServerApi.respond(exchange, 422, "[{\"field\":\"simultaneousUse\",\"message\":\"a whole number\"}]");
                return;
            }
            if (USERS.containsKey(name)) {
                FakeServerApi.respond(exchange, 409, "{\"error\":\"a user " + name + " exists already\"}");
                return;
            }
            boolean generated = "true".equals(u.getString("generatePassword"));
            USERS.put(name, shown(u, null, 1));
            FakeServerApi.respond(exchange, 201, "{\"name\":\"" + name + "\",\"version\":1" + (generated ? ",\"password\":\""
                    + GENERATED + "\"" : "") + "}");
            return;
        }
        String name = path.substring("/users/staff/".length());
        if (DeviceLog.hex(name) != null && !USERS.containsKey(name)) { // a device in any notation, as the servers find it
            String hex = DeviceLog.hex(name);
            name = USERS.keySet().stream().filter(n -> hex.equals(DeviceLog.hex(n))).findFirst().orElse(name);
        }
        if (name.startsWith("unread-") || name.equals(SILENT.get()) && !method.equals("GET")) { // no answer
            exchange.close();
            return;
        }
        if (name.equals(REFUSED.get()) && !method.equals("GET")) {
            FakeServerApi.respond(exchange, 422, "[{\"field\":\"groups\",\"message\":\"refused by the store\"}]");
            return;
        }
        if (name.equals(STORE_DOWN.get())) {
            FakeServerApi.respond(exchange, 503, "{\"error\":\"connection refused\"}");
            return;
        }
        io.vertx.core.json.JsonObject was = USERS.get(name);
        if (was == null) {
            FakeServerApi.respond(exchange, 404, "{\"error\":\"no user " + name + "\"}");
            return;
        }
        switch (method) {
            case "GET" -> FakeServerApi.respond(exchange, 200, was.encode());
            case "PUT" -> {
                if (!String.valueOf(was.getLong("version")).equals(match)) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                    return;
                }
                io.vertx.core.json.JsonObject u = new io.vertx.core.json.JsonObject(body).put("name", name);
                long v = was.getLong("version") + 1;
                boolean generated = "true".equals(u.getString("generatePassword"));
                USERS.put(name, shown(u, was, v));
                FakeServerApi.respond(exchange, 200, "{\"name\":\"" + name + "\",\"version\":" + v + (generated
                        ? ",\"password\":\"" + GENERATED + "\"" : "") + "}");
            }
            case "DELETE" -> {
                if (!String.valueOf(was.getLong("version")).equals(match)) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                    return;
                }
                USERS.remove(name);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            }
            default -> FakeServerApi.respond(exchange, 405, "{}");
        }
    }

    /** Whether the servers also have the directory store "ad" (blocked in "staff"); tests that need it switch it on. */
    static final java.util.concurrent.atomic.AtomicBoolean WITH_DIRECTORY = new java.util.concurrent.atomic.AtomicBoolean();

    /** The groups of the store "staff", by name, as the API shows them. */
    static final Map<String, io.vertx.core.json.JsonObject> GROUPS = new java.util.concurrent.ConcurrentSkipListMap<>();

    static void groups(HttpExchange exchange, String path, String method, String body, String match)
            throws IOException {
        if (path.equals("/users/groups/staff")) {
            if (method.equals("GET")) {
                io.vertx.core.json.JsonArray list = new io.vertx.core.json.JsonArray();
                GROUPS.values().forEach(list::add);
                FakeServerApi.respond(exchange, 200, new io.vertx.core.json.JsonObject().put("groups", list).encode());
                return;
            }
            io.vertx.core.json.JsonObject g = new io.vertx.core.json.JsonObject(body);
            String name = g.getString("name", "");
            if (!g.getString("vlan", "").isEmpty() && !g.getString("vlan").matches("[1-9]\\d{0,3}")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":\"vlan\",\"message\":\"a VLAN from 1 to 4094\"}]");
                return;
            }
            if (GROUPS.containsKey(name)) {
                FakeServerApi.respond(exchange, 409, "{\"error\":\"a group " + name + " exists already\"}");
                return;
            }
            GROUPS.put(name, g.put("members", 0L).put("version", 1L));
            FakeServerApi.respond(exchange, 201, "{\"name\":\"" + name + "\",\"version\":1}");
            return;
        }
        String name = path.substring("/users/groups/staff/".length());
        io.vertx.core.json.JsonObject was = GROUPS.get(name);
        if (was == null) {
            FakeServerApi.respond(exchange, 404, "{\"error\":\"no group " + name + "\"}");
            return;
        }
        if (method.equals("GET")) {
            FakeServerApi.respond(exchange, 200, was.encode());
            return;
        }
        if (!String.valueOf(was.getLong("version")).equals(match)) {
            FakeServerApi.respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
            return;
        }
        if (method.equals("DELETE")) {
            GROUPS.remove(name);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        if (new io.vertx.core.json.JsonObject(body).getString("onlyWhen", "").equals("NAS-Port")) {
            FakeServerApi.respond(exchange, 422, "[{\"field\":\"onlyWhen\",\"message\":\"onlyWhen: expected an operator"
                    + " (:=, =, ==, +=, …) at column 9\"}]");
            return;
        }
        long v = was.getLong("version") + 1;
        GROUPS.put(name, new io.vertx.core.json.JsonObject(body).put("name", name).put("members",
                was.getLong("members")).put("version", v));
        FakeServerApi.respond(exchange, 200, "{\"name\":\"" + name + "\",\"version\":" + v + "}");
    }

    /** A user written, as GET then shows it: the password's kind, never the password. */
    static io.vertx.core.json.JsonObject shown(io.vertx.core.json.JsonObject u, io.vertx.core.json.JsonObject was,
            long version) {
        String kind = "certificate".equals(u.getString("logsInWith")) ? "none"
                : u.containsKey("passwordWorksWith") ? ("pap".equals(u.getString("passwordWorksWith")) ? "bcrypt" : "nt")
                : was == null ? "none" : was.getString("password", "none");
        io.vertx.core.json.JsonObject out = new io.vertx.core.json.JsonObject().put("name", u.getString("name"))
                .put("device", DeviceLog.hex(u.getString("name")) != null)
                .put("logsInWith", "mac".equals(u.getString("logsInWith")) && !"true".equals(u.getString("disabled"))
                        ? "mac" : kind.equals("none") ? "certificate" : "password")
                .put("fullName", u.getString("fullName", "")).put("groups", u.getString("groups", ""))
                .put("password", kind).put("disabled", "true".equals(u.getString("disabled")))
                .put("replies", u.getString("replies", "")).put("version", version);
        for (String f : List.of("expiration", "loginTime", "simultaneousUse", "poolName")) {
            if (!u.getString(f, "").isEmpty()) {
                out.put(f, u.getString(f));
            }
        }
        return out;
    }
}
