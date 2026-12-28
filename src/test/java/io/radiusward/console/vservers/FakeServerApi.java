/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A RADIUS server's management API for the console's tests, answered area by area: {@link FakeVirtualServers},
 * {@link FakeNasClients}, {@link FakeUsers}, {@link FakeNetwork} and {@link FakeCertificates}; and here TACACS+ rules,
 * traces, sinks, what the servers loaded, and CoA.
 */
public class FakeServerApi implements QuarkusTestResourceLifecycleManager {

    static final String TOKEN = "a-config-token-of-16";

    static final AtomicLong VERSIONS = new AtomicLong(1);

    // JSON by hand: this runs on the JDK server's threads, where Vert.x JSON cannot start outside Quarkus' class loader

    private HttpServer server;

    static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The {@code "key":"value"} pairs of a request's flat {@code settings} object. */
    static Map<String, String> settings(String body) {
        Map<String, String> out = new TreeMap<>();
        int at = body.indexOf("\"settings\":{");
        if (at < 0) {
            return out;
        }
        String inner = body.substring(at + "\"settings\":{".length(), body.indexOf('}', at));
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([^\"]+)\":\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(inner);
        while (m.find()) { // a value may hold an escaped quote: Operator-Name = \"x\"
            out.put(m.group(1), m.group(2).replace("\\\"", "\"").replace("\\\\", "\\"));
        }
        return out;
    }

    static String field(String body, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\":\"([^\"]*)\"").matcher(body);
        return m.find() ? m.group(1) : null;
    }

    /**
     * What requests are answered instead, {@code 503 {"error":…}}, or not at all when empty, by the start of their
     * {@code GET /path}; none by default.
     */
    static final Map<String, String> BROKEN = new java.util.concurrent.ConcurrentHashMap<>();

    /** A part of the API, behind {@link #BROKEN}. */
    private void context(String path, com.sun.net.httpserver.HttpHandler handler) {
        server.createContext(path, exchange -> {
            String asked = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
            String as = BROKEN.entrySet().stream().filter(e -> asked.startsWith(e.getKey())).map(Map.Entry::getValue)
                    .findFirst().orElse(null);
            if (as == null) {
                handler.handle(exchange);
            } else if (as.isEmpty()) {
                exchange.close();
            } else {
                exchange.getRequestBody().readAllBytes();
                respond(exchange, Integer.parseInt(as.substring(0, 3)), as.substring(3).strip());
            }
        });
    }

    @Override
    public Map<String, String> start() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            // requests side by side, as the servers' CoA API answers them (radiusward with ADR 0036 amended)
            server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        context("/virtual-servers", exchange -> {
            try {
                FakeVirtualServers.handle(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        context("/proxy", exchange -> {
            try {
                FakeNetwork.network(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        context("/pools", exchange -> {
            try {
                FakeNetwork.network(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        context("/certificates", exchange -> {
            try {
                FakeCertificates.certificates(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        context("/tacacs/", exchange -> {
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/tacacs/rules/file")) {
                byte[] text = "contractor-1  deny\n".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                exchange.getResponseHeaders().set("X-Rules-Sha256", "abc123");
                exchange.sendResponseHeaders(200, text.length);
                try (java.io.OutputStream out = exchange.getResponseBody()) {
                    out.write(text);
                }
                return;
            }
            if (path.equals("/tacacs/rules")) {
                String rules = TACACS_RULES.get();
                respond(exchange, rules == null ? 404 : 200, rules == null ? "{\"error\":\"no TACACS+ rules file\"}" : rules);
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            TACACS_CHECKS.add(body);
            if (!body.contains("\"user\":\"") || body.contains("\"user\":\"\"")) {
                respond(exchange, 422, "[{\"field\":\"user\",\"message\":\"the user's name\"}]");
            } else if (body.contains("\"device\":\"fw-edge-1\"")) {
                respond(exchange, 200, "{\"permitted\":false,\"line\":0,\"reason\":\"no rule matches\","
                        + "\"groupsFrom\":\"stores\",\"groups\":[]}");
            } else if (body.contains("\"command\":\"show version\"")) { // as the servers answer a permit by a set
                respond(exchange, 200, "{\"permitted\":true,\"line\":15,\"reason\":\"permitted by show-only of line"
                        + " 15\",\"groupsFrom\":\"given\",\"groups\":[\"helpdesk\"],\"commandSet\":\"show-only\","
                        + "\"pattern\":\"show(\\\\s+.*)?\"}");
            } else if (body.contains("\"command\":\"reload\"")) { // the built-in set all: no line of its own
                respond(exchange, 200, "{\"permitted\":true,\"line\":14,\"reason\":\"permitted by all of line 14\","
                        + "\"groupsFrom\":\"given\",\"groups\":[\"netops\"],\"commandSet\":\"all\",\"pattern\":\".*\"}");
            } else if (body.contains("\"command\":\"\"")) {
                respond(exchange, 200, "{\"permitted\":true,\"line\":11,\"reason\":\"shell by line 11\","
                        + "\"groupsFrom\":\"given\",\"groups\":[\"helpdesk\"],\"priv-lvl\":1,\"timeout\":60}");
            } else {
                respond(exchange, 200, "{\"permitted\":false,\"line\":11,\"reason\":\"denied by show-only of line"
                        + " 11\",\"groupsFrom\":\"stores\",\"knownIn\":\"local\",\"groups\":[\"Helpdesk\"],"
                        + "\"commandSet\":\"show-only\","
                        + "\"pattern\":\".*\"}");
            }
        });
        context("/trace", exchange -> { // ADR 0052, amended
            if (!("Bearer " + TRACE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            if (!method.equals("GET")) {
                TRACE_CALLS.add(method + " " + path + (query == null ? "" : "?" + query));
            }
            if (method.equals("POST")) {
                java.util.Map<String, String> q = new java.util.HashMap<>();
                for (String kv : (query == null ? "" : query).split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) {
                        q.put(kv.substring(0, eq), java.net.URLDecoder.decode(kv.substring(eq + 1),
                                StandardCharsets.UTF_8)); // as the servers read a query
                    }
                }
                TRACES.add("{\"id\":\"t" + (TRACES.size() + 1) + "\",\"by\":\"" + q.getOrDefault("by", "") + "\","
                        + "\"reason\":\"" + q.getOrDefault("reason", "") + "\",\"" + (q.containsKey("nas") ? "nas"
                        : q.containsKey("station") ? "station" : "user") + "\":\"" + (q.containsKey("nas") ? q.get("nas")
                        : q.containsKey("station") ? q.get("station").toLowerCase(java.util.Locale.ROOT).replaceAll("[^0-9a-z]", "")
                        : q.get("user")) + "\","
                        + "\"until\":\"" + java.time.Instant.now().plusSeconds(900) + "\"}");
            } else if (method.equals("DELETE")) {
                String id = path.substring("/trace/".length());
                if (!TRACES.removeIf(t -> t.contains("\"id\":\"" + id + "\""))) {
                    respond(exchange, 404, "{\"error\":\"no such trace condition\"}");
                    return;
                }
            }
            respond(exchange, 200, "{\"maxPerSecond\":50,\"capped\":0,\"conditions\":[" + String.join(",", TRACES)
                    + "]}");
        });
        context("/sinks", exchange -> {
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            String sinks = SINKS.get();
            respond(exchange, sinks == null ? 404 : 200, sinks == null ? "{\"error\":\"not found\"}" : sinks);
        });
        context("/loaded", exchange -> {
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            respond(exchange, 200, LOADED.get());
        });
        context("/coa", exchange -> {
            try {
                if (!("Bearer " + COA_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                    return;
                }
                String query = exchange.getRequestURI().getQuery();
                COA_CALLS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + "?" + query);
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                COA_BODIES.add(body);
                String as = COA_ANSWER.get();
                if (as != null) { // "409 {…}": that answer; empty: none
                    if (as.isEmpty()) {
                        exchange.close();
                    } else {
                        respond(exchange, Integer.parseInt(as.substring(0, 3)), as.substring(3).strip());
                    }
                    return;
                }
                if (body.contains("Unanswered") && query.endsWith("00000000-0000-0000-0000-000000000000")) {
                    exchange.close(); // the check of an attribute, not answered
                    return;
                }
                if (body.contains("No-Such-Attribute")) { // as the servers refuse what their dictionaries lack
                    respond(exchange, 400, "{\"error\":\"request body: no attribute No-Such-Attribute\"}");
                    return;
                }
                if (exchange.getRequestURI().getPath().endsWith("/close")) { // ADR 0082: in the cluster, not the NAS
                    String key = query == null ? "" : query.substring(query.indexOf('=') + 1);
                    switch (key.substring(Math.max(0, key.length() - 1))) {
                        case "2", "3" -> respond(exchange, 200, "{\"result\":\"closed\"}");
                        case "9" -> respond(exchange, 409, "{\"error\":\"the cluster does not close sessions yet\"}");
                        default -> respond(exchange, 404, "{\"error\":\"no open session has this key\"}");
                    }
                    return;
                }
                if (query.startsWith("session-key=")) { // one session by its key (ADR 0036, amended)
                    String key = query.substring("session-key=".length());
                    if (key.endsWith("e")) { // the servers have too many waiting already
                        respond(exchange, 503, "{\"error\":\"busy\"}");
                        return;
                    }
                    if (key.endsWith("8")) { // a NAS slow to answer
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    respond(exchange, 200, "{\"sessions\":[" + switch (key.substring(key.length() - 1)) {
                        case "1", "8" -> "{\"nas\":\"hotel\",\"session\":\"s-1\",\"user\":\"dora\",\"result\":\"ack\"}";
                        case "2" -> "{\"nas\":\"hotel\",\"session\":\"s-2\",\"user\":\"eli\",\"result\":\"nak\","
                                + "\"errorCause\":503}";
                        case "3" -> "{\"nas\":\"hotel\",\"session\":\"s-3\",\"user\":\"gus\",\"result\":\"timeout\"}";
                        case "4" -> "{\"nas\":\"hotel\",\"session\":\"s-4\",\"user\":\"hal\",\"result\":\"nak\","
                                + "\"errorCause\":404}";
                        default -> "";
                    } + "]}");
                    return;
                }
                String user = query.replaceAll(".*user=([^&]*).*", "$1");
                String sessions = switch (user) {
                    case "d.silva" -> "{\"nas\":\"ap-1\",\"session\":\"0001\",\"user\":\"d.silva\",\"result\":\"ack\"}";
                    case "stubborn" -> "{\"nas\":\"ap-1\",\"session\":\"0002\",\"user\":\"stubborn\",\"result\":\"nak\","
                            + "\"errorCause\":503}";
                    default -> "";
                };
                respond(exchange, 200, "{\"sessions\":[" + sessions + "]}");
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        context("/users", FakeUsers::users); // ADR 0083
        context("/nas-clients", exchange -> {
            try {
                FakeNasClients.nas(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        return Map.of(
                "quarkus.rest-client.radiusward.url", url,
                "quarkus.rest-client.radiusward-config.url", url,
                "radiusward.config.token", TOKEN,
                "radiusward.api.token", COA_TOKEN,
                "radiusward.trace.token", TRACE_TOKEN);
    }

    /** {@code GET /tacacs/rules} (ADR 0081): a test sets it; {@code null}: no rules file (404). */
    static final java.util.concurrent.atomic.AtomicReference<String> TACACS_RULES = new java.util.concurrent.atomic.AtomicReference<>();

    /** Every {@code POST /tacacs/check} body. */
    static final List<String> TACACS_CHECKS = new CopyOnWriteArrayList<>();

    /** What the servers report they loaded ({@code GET /loaded}, ADR 0080): a test sets it. */
    static final java.util.concurrent.atomic.AtomicReference<String> LOADED = new java.util.concurrent.atomic.AtomicReference<>(
            "{\"servers\":[],\"same\":{}}");

    /** The servers' coa.api.token, which the console is given in these tests. */
    static final String COA_TOKEN = "coa-token-0123456789abcdef";

    static final String TRACE_TOKEN = "trace-token-0123456789abcdef";

    /** The trace conditions running, as the servers list them; every POST and DELETE /trace a test made. */
    static final List<String> TRACES = new CopyOnWriteArrayList<>();

    static final List<String> TRACE_CALLS = new CopyOnWriteArrayList<>();

    /** Every CoA API call: method, path and query. */
    /** {@code GET /sinks}: a test sets it; {@code null}: servers from before it (404). */
    static final java.util.concurrent.atomic.AtomicReference<String> SINKS =
            new java.util.concurrent.atomic.AtomicReference<>("{\"logPosition\":9000,\"sinks\":["
                    + "{\"name\":\"pg\",\"required\":true,\"detached\":false,\"resync\":false,\"behindBytes\":0,"
                    + "\"caughtUp\":true,\"leaseHeld\":true,\"owner\":1},{\"name\":\"kafka\",\"required\":false,"
                    + "\"detached\":false,\"resync\":false,\"behindBytes\":12288,\"caughtUp\":false,\"leaseHeld\":true,"
                    + "\"owner\":2}]}");

    static final List<String> COA_CALLS = new CopyOnWriteArrayList<>();

    /** What every CoA request is answered, {@code 409 {"error":…}}, or not at all when empty; {@code null}: by its key. */
    static final java.util.concurrent.atomic.AtomicReference<String> COA_ANSWER =
            new java.util.concurrent.atomic.AtomicReference<>();

    static final List<String> COA_BODIES = new CopyOnWriteArrayList<>();

    static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    @Override
    public void stop() {
        if (server != null) {
            server.stop(0);
        }
    }
}
