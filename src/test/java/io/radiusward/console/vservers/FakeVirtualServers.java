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
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code /virtual-servers} (ADR 0074): {@code default} and {@code harbour} from the file, and rows of the configuration
 * database that the write API creates, replaces and deletes with {@code If-Match}, refusing a taken port (422) and a stale
 * version (412) as the server does.
 */
final class FakeVirtualServers {

    private FakeVirtualServers() {}

    /** Requests on harbour's auth socket; a test raises it to see a rate. */
    static final AtomicLong HARBOUR_AUTH = new AtomicLong(40);

    /** The secret a rotation makes. */
    static final String ROTATED = "Rt8w-new1-Zb3n-Hc6y";

    /** The secret a catch-all gets: what the server would generate. */
    static final String SECRET = "Xq7v-29Lm-pR4e-Kt8w";

    /** A row of the configuration database: its settings and version. */
    record Row(Map<String, String> settings, long version) {}

    /** The secret settings of the database's virtual servers, by name only (V6e); and the last values sent. */
    static final Map<String, java.util.TreeSet<String>> VS_SECRETS = new java.util.concurrent.ConcurrentHashMap<>();

    static final List<String> VS_SECRET_WRITES = new CopyOnWriteArrayList<>();

    /** The logins tested (V5g): virtual server and body. */
    static final List<String> LOGIN_TESTS = new CopyOnWriteArrayList<>();

    /** The store checks asked for (V6f): virtual server and body. */
    static final List<String> STORE_CHECKS = new CopyOnWriteArrayList<>();

    /** The write's {@code secrets}: a value sets one, {@code null} removes it. */
    static void vsSecrets(String name, String body) {
        int at = body.indexOf("\"secrets\":{");
        if (at < 0) {
            return;
        }
        String object = body.substring(at + 11, body.indexOf('}', at) + 1);
        VS_SECRET_WRITES.add(name + " " + object);
        java.util.TreeSet<String> names = VS_SECRETS.computeIfAbsent(name, n -> new java.util.TreeSet<>());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([^\"]+)\":(null|\"[^\"]*\")").matcher(object);
        while (m.find()) {
            if (m.group(2).equals("null")) {
                names.remove(m.group(1));
            } else {
                names.add(m.group(1));
            }
        }
    }

    static final Map<String, Row> ROWS = new ConcurrentHashMap<>();

    /** Whether the servers run TACACS+: a test switches it to see the form follow. */
    static final java.util.concurrent.atomic.AtomicBoolean TACACS = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Until when a row's previous catch-all secret is accepted, by name (a rotation's overlap). */
    static final Map<String, String> PREVIOUS_UNTIL = new ConcurrentHashMap<>();

    /** Ports a row moved away from that still drain, by virtual server. */
    static final Map<String, Integer> DRAINING = new ConcurrentHashMap<>();

    /** Every write as it came: method, path, If-Match and body. */
    static final List<String> WRITES = new CopyOnWriteArrayList<>();

    static String harbour() {
        return "{\"name\":\"harbour\",\"source\":\"file\",\"host\":\"0.0.0.0\",\"ports\":["
                + "{\"socket\":\"accounting\",\"transport\":\"udp\",\"port\":21813,\"state\":\"listening\",\"requests\":10},"
                + "{\"socket\":\"auth\",\"transport\":\"udp\",\"port\":21812,\"state\":\"listening\",\"requests\":"
                + HARBOUR_AUTH.get() + "},"
                + "{\"socket\":\"radsec\",\"transport\":\"tls\",\"port\":21814,\"state\":\"listening\","
                + "\"certificate\":\"default\",\"trustedCas\":[\"CN=Harbour Devices CA\"]},"
                + "{\"socket\":\"tacacs\",\"transport\":\"tcp\",\"port\":21818,\"state\":\"listening\"},"
                + "{\"socket\":\"tacacs\",\"transport\":\"tls\",\"port\":21819,\"state\":\"listening\","
                + "\"certificate\":\"default\",\"trustedCas\":[\"CN=Harbour Devices CA\"]}],\"unknownNas\":3,\"nas\":[{\"name\":\"hotel\"},{\"name\":\"lobby-aps\"}],"
                + (HARBOUR_OWN_AUTH.get() ? HARBOUR_OWN : DEFAULT_AUTH)
                + "\"proxy\":{\"settings\":\"none\",\"realms\":[]}}";
    }

    /** Whether harbour reports authentication settings of its own (a test of the comparison sets it). */
    static final java.util.concurrent.atomic.AtomicBoolean HARBOUR_OWN_AUTH = new java.util.concurrent.atomic.AtomicBoolean();

    /** default's, as a server with the detailed report (V5a) sends it. */
    static final String DEFAULT_AUTH = "\"authentication\":{\"settings\":\"default\",\"stores\":[\"users\"],"
            + "\"storeDetails\":[{\"name\":\"users\",\"type\":\"sql\",\"pap\":true,\"chap\":true,\"mschap\":true}],"
            + "\"eap\":{\"methods\":[\"tls\",\"peap\"],\"certificate\":\"CN=radius.example.org,O=Example\","
            + "\"trustedCas\":[\"CN=Corp Device CA\"],\"peapInner\":[\"mschapv2\"],\"ttlsInner\":[],"
            + "\"tlsVersions\":[\"TLSv1.2\",\"TLSv1.3\"]},\"totp\":{\"mode\":\"challenge\",\"digits\":6},"
            + "\"rejectDelayMillis\":1000,\"pools\":[\"staff\"],\"counters\":[],\"rules\":true},";

    static final String HARBOUR_OWN = "\"authentication\":{\"settings\":\"own\",\"stores\":[\"lobby\"],"
            + "\"storeDetails\":[{\"name\":\"lobby\",\"type\":\"file\",\"pap\":true,\"chap\":false,\"mschap\":false,"
            + "\"path\":\"/etc/radiusward/lobby-users\"}],"
            + "\"eap\":{\"methods\":[],\"trustedCas\":[]},\"totp\":{\"mode\":\"append\",\"digits\":8},"
            + "\"rejectDelayMillis\":250,\"pools\":[],\"counters\":[\"daily\"],\"rules\":false,"
            + "\"timeZone\":\"Europe/Kyiv\"},";

    static final String DEFAULT = "{\"name\":\"default\",\"source\":\"file\",\"host\":\"10.8.0.10\",\"ports\":["
            + "{\"socket\":\"accounting\",\"transport\":\"udp\",\"port\":1813,\"state\":\"listening\",\"requests\":5},"
            + "{\"socket\":\"auth\",\"transport\":\"udp\",\"port\":1812,\"state\":\"listening\",\"requests\":7}],"
            + "\"unknownNas\":0,\"nas\":[{\"name\":\"core\"}]," + DEFAULT_AUTH
            + "\"proxy\":{\"settings\":\"none\",\"realms\":[]}}";

    /** Puts row {@code name} in the database, as another console or the admin tool would. */
    static long put(String name, Map<String, String> settings) {
        long version = FakeServerApi.VERSIONS.incrementAndGet();
        ROWS.put(name, new Row(new TreeMap<>(settings), version));
        return version;
    }

    /** A database row as {@code GET /virtual-servers/{name}} shows it. */
    static String row(String name, Row r) {
        StringBuilder ports = new StringBuilder();
        r.settings().forEach((k, v) -> {
            if (k.endsWith(".port")) {
                // as the server names them: a purpose and a transport apart (PortKind's API names)
                String[] st = switch (k) {
                    case "auth.port" -> new String[] {"auth", "udp"};
                    case "accounting.port" -> new String[] {"accounting", "udp"};
                    case "radsec.port" -> new String[] {"radsec", "tls"};
                    case "dtls.port" -> new String[] {"dtls", "dtls"};
                    case "tcp.auth.port" -> new String[] {"auth", "tcp"};
                    case "tcp.accounting.port" -> new String[] {"accounting", "tcp"};
                    case "tacacs.tls.port" -> new String[] {"tacacs", "tls"};
                    case "tacacs.plain.port" -> new String[] {"tacacs", "tcp"};
                    default -> new String[] {k, "udp"};
                };
                ports.append(ports.isEmpty() ? "" : ",").append("{\"socket\":").append(FakeServerApi.q(st[0]))
                        .append(",\"transport\":").append(FakeServerApi.q(st[1]))
                        .append(st[1].equals("tls") ? ",\"certificate\":\"default\",\"trustedCas\":[\"CN=Harbour Devices CA,O=Example\"]" : "")
                        .append(",\"port\":").append(v)
                        .append(",\"state\":\"listening\",\"requests\":0}");
            }
        });
        Integer old = DRAINING.get(name);
        if (old != null) {
            ports.append(ports.isEmpty() ? "" : ",").append("{\"socket\":\"accounting\",\"transport\":\"udp\",\"port\":")
                    .append(old).append(",\"state\":\"draining\",\"requests\":3}");
        }
        StringBuilder settings = new StringBuilder();
        r.settings().forEach((k, v) -> settings.append(settings.isEmpty() ? "" : ",").append(FakeServerApi.q(k)).append(':')
                .append(FakeServerApi.q(k.endsWith("password") ? "(hidden)" : v)));
        boolean catchAll = r.settings().containsKey("catch-all.address");
        return "{\"name\":" + FakeServerApi.q(name) + ",\"source\":\"database\",\"host\":"
                + FakeServerApi.q(r.settings().getOrDefault("listen.host", "0.0.0.0")) + ",\"ports\":[" + ports
                + "],\"unknownNas\":0,\"nas\":[" + (catchAll ? "{\"name\":" + FakeServerApi.q(name + "-catch-all") + (PREVIOUS_UNTIL.containsKey(name)
                        ? ",\"previousSecret\":{\"until\":" + FakeServerApi.q(PREVIOUS_UNTIL.get(name)) + ",\"accepted\":true,"
                                + "\"withPrevious\":8310,\"withCurrent\":1240}" : "") + "}" : "")
                + "],\"authentication\":" + (r.settings().containsKey("auth.stores")
                        ? "{\"settings\":\"own\",\"stores\":[" + FakeServerApi.q(r.settings().get("auth.stores")) + "],\"pools\":["
                                + String.join(",", java.util.Arrays.stream(r.settings().getOrDefault("auth.pools", "")
                                        .split(",")).map(String::trim).filter(x -> !x.isEmpty()).map(FakeServerApi::q)
                                        .toList()) + "],\"counters\":["
                                + String.join(",", java.util.Arrays.stream(r.settings().getOrDefault("auth.counters", "")
                                        .split(",")).map(String::trim).filter(x -> !x.isEmpty()).map(FakeServerApi::q)
                                        .toList()) + "]},"
                        : "{\"settings\":\"default\",\"stores\":[\"users\"]},")
                + "\"proxy\":{\"settings\":\"" + (r.settings().containsKey("proxy.enabled") ? "own" : "none")
                + "\",\"realms\":[" + String.join(",", r.settings().entrySet().stream()
                        .filter(e -> e.getKey().matches("realm\\.[^.]+\\.name")).map(e -> FakeServerApi.q(e.getValue())).toList())
                + "]},\"version\":" + r.version() + ",\"settings\":{"
                + settings + "},\"secrets\":[" + String.join(",", VS_SECRETS.getOrDefault(name, new java.util.TreeSet<>())
                        .stream().map(FakeServerApi::q).toList()) + "]" + (catchAll ? ",\"catchAll\":{\"entry\":" + FakeServerApi.q(name + "-catch-all") + ",\"previousUntil\":"
                        + (PREVIOUS_UNTIL.containsKey(name) ? FakeServerApi.q(PREVIOUS_UNTIL.get(name)) : "null") + "}" : "")
                + ",\"servers\":[{\"server\":1,\"transport\":\"udp\",\"address\":\"0.0.0.0\",\"port\":"
                + r.settings().entrySet().stream().filter(e -> e.getKey().endsWith(".port")).map(Map.Entry::getValue)
                        .findFirst().orElse("0")
                + ",\"state\":\"listening\",\"stale\":false}]}"; // a virtual server without UDP reports its others
    }

    static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (!("Bearer " + FakeServerApi.TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            FakeServerApi.respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String[] parts = path.split("/"); // "", "virtual-servers", name, ...
        String name = parts.length > 2 ? parts[2] : null;
        if (method.equals("POST") && path.endsWith("/login-test")) { // V5g: decided, nothing leased or logged
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            LOGIN_TESTS.add(name + " " + body);
            boolean right = body.contains("\"user\":\"nemo\"") && body.contains("\"password\":\"arctangent\"");
            FakeServerApi.respond(exchange, 200, right
                    ? "{\"virtualServer\":" + FakeServerApi.q(name) + ",\"user\":\"nemo\",\"decision\":\"Access-Accept\",\"reason\":\"\","
                            + "\"steps\":[\"request: User-Name = nemo, User-Password = <16 bytes>\",\"user found in store local\","
                            + "\"address from pool staff: not leased in a test\","
                            + "\"reply: Session-Timeout = 3600, Tunnel-Private-Group-Id = 100\"]}"
                    : "{\"virtualServer\":" + FakeServerApi.q(name) + ",\"user\":\"x\",\"decision\":\"Access-Reject\","
                            + "\"reason\":\"wrong password\",\"steps\":[\"request: User-Name = x\","
                            + "\"credentials or method rejected\"]}");
            return;
        }
        if (method.equals("POST") && path.endsWith("/store-check")) { // V6f: nothing stored
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            STORE_CHECKS.add(name + " " + body);
            String p = FakeServerApi.settings(body).getOrDefault("path", "");
            FakeServerApi.respond(exchange, 200, p.startsWith("/missing")
                    ? "{\"store\":\"x\",\"ok\":false,\"message\":\"path: cannot read " + p + "\"}"
                    : "{\"store\":\"x\",\"ok\":true,\"millis\":12}");
            return;
        }
        if (method.equals("GET")) {
            if (name == null) {
                StringBuilder all = new StringBuilder(DEFAULT).append(',').append(harbour());
                // as the server: the list carries no catch-all object, only a single virtual server's answer does
                new TreeMap<>(ROWS).forEach((n, r) -> all.append(',')
                        .append(row(n, r).replaceAll(",\"catchAll\":\\{[^}]*\\}", "")));
                // as the server: the list carries no version, settings or secrets either (the single answer does)
                String listed = all.toString()
                        .replaceAll(",\"version\":\\d+", "")
                        .replaceAll(",\"settings\":\\{[^{}]*\\}", "")
                        .replaceAll(",\"secrets\":\\[[^\\]]*\\]", "");
                FakeServerApi.respond(exchange, 200, "{\"transports\":{\"auth\":true,\"radsec\":false,\"dtls\":true,\"tcp\":false,"
                        + "\"tacacs\":" + TACACS.get() + "},\"virtualServers\":[" + listed + "]}");
            } else if (name.equals("harbour") && parts.length == 3) {
                FakeServerApi.respond(exchange, 200, harbour());
            } else if (name.equals("default") && parts.length == 3) {
                FakeServerApi.respond(exchange, 200, DEFAULT);
            } else if (ROWS.containsKey(name) && parts.length == 3) {
                FakeServerApi.respond(exchange, 200, row(name, ROWS.get(name)));
            } else if (ROWS.containsKey(name) && path.endsWith("/impact")) {
                Row r = ROWS.get(name);
                StringBuilder ports = new StringBuilder();
                r.settings().forEach((k, v) -> {
                    if (k.endsWith(".port")) {
                        ports.append(ports.isEmpty() ? "" : ",").append(FakeServerApi.q(v + "/udp"));
                    }
                });
                String nas = r.settings().containsKey("catch-all.address") ? FakeServerApi.q(name + "-catch-all") : "";
                FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"source\":\"database\",\"nasEntries\":[" + nas
                        + "],\"ports\":[" + ports + "],\"requests\":12}");
            } else {
                FakeServerApi.respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
            }
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
        WRITES.add(method + " " + path + " " + ifMatch + " " + body);
        switch (method) {
            case "POST" -> {
                if (path.endsWith("/secret/rotate")) {
                    Row r = ROWS.get(name);
                    if (r == null || !r.settings().containsKey("catch-all.address")) {
                        FakeServerApi.respond(exchange, 409, "{\"error\":\"virtual server " + name + " has no catch-all secret\"}");
                    } else if (PREVIOUS_UNTIL.containsKey(name)) {
                        FakeServerApi.respond(exchange, 409, "{\"error\":\"virtual server " + name + ": the previous secret is accepted"
                                + " until " + PREVIOUS_UNTIL.get(name) + "; end that overlap first\"}");
                    } else {
                        String until = body.contains("\"0s\"") ? null : "2099-01-02T03:04:00Z";
                        if (until != null) {
                            PREVIOUS_UNTIL.put(name, until);
                        }
                        FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + r.version() + ",\"secret\":"
                                + FakeServerApi.q(ROTATED) + (until == null ? "" : ",\"previousUntil\":" + FakeServerApi.q(until)) + ",\"applied\":true}");
                    }
                    return;
                }
                if (path.endsWith("/api-token/rotate")) { // ADR 0074, V4c amended
                    Row r = ROWS.get(name);
                    java.util.Set<String> secrets = VS_SECRETS.computeIfAbsent(name, k -> new java.util.TreeSet<>());
                    if (r == null) {
                        FakeServerApi.respond(exchange, 409, "{\"error\":\"virtual server " + name + " is defined in the configuration"
                                + " file: its API token is set there\"}");
                    } else if (secrets.contains("api.token.previous")) {
                        FakeServerApi.respond(exchange, 409, "{\"error\":\"virtual server " + name + ": its previous API token is"
                                + " accepted until " + r.settings().get("api.token.previous.until") + "; end that overlap"
                                + " first\"}");
                    } else {
                        boolean had = secrets.contains("api.token");
                        String until = had && !body.contains("\"0s\"") ? "2099-01-02T03:04:00Z" : null;
                        secrets.add("api.token");
                        if (until != null) {
                            secrets.add("api.token.previous");
                            r.settings().put("api.token.previous.until", until);
                        }
                        FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + r.version() + ",\"token\":"
                                + FakeServerApi.q(ROTATED_TOKEN) + ",\"previousUntil\":" + (until == null ? "null" : FakeServerApi.q(until)) + "}");
                    }
                    return;
                }
                if (path.endsWith("/api-token/end-overlap")) {
                    VS_SECRETS.getOrDefault(name, new java.util.TreeSet<>()).remove("api.token.previous");
                    Row r = ROWS.get(name);
                    if (r != null) {
                        r.settings().remove("api.token.previous.until");
                    }
                    FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"previousUntil\":null}");
                    return;
                }
                if (path.endsWith("/secret/end-overlap")) {
                    PREVIOUS_UNTIL.remove(name);
                    FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"previous\":null}");
                    return;
                }
                if (path.endsWith("/close")) {
                    if (DRAINING.remove(name) == null) {
                        FakeServerApi.respond(exchange, 409, "{\"error\":\"no such port to close\"}");
                    } else {
                        FakeServerApi.respond(exchange, 204, "");
                    }
                    return;
                }
                String n = FakeServerApi.field(body, "name");
                Map<String, String> settings = FakeServerApi.settings(body);
                if (ROWS.containsKey(n) || n.equals("harbour") || n.equals("default")) {
                    FakeServerApi.respond(exchange, 409, "{\"error\":\"virtual server " + n + " exists already\"}");
                } else if (refused(exchange, settings)) {
                    return;
                } else {
                    long v = put(n, settings);
                    vsSecrets(n, body);
                    written(exchange, 201, n, v, settings.containsKey("catch-all.address"));
                }
            }
            case "PUT" -> {
                Row r = ROWS.get(name);
                if (r == null) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
                } else if (ifMatch == null) {
                    FakeServerApi.respond(exchange, 428, "{\"error\":\"If-Match required\"}");
                } else if (!ifMatch.replace("\"", "").equals(Long.toString(r.version()))) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    Map<String, String> settings = FakeServerApi.settings(body);
                    if (refused(exchange, settings)) {
                        return;
                    }
                    boolean added = settings.containsKey("catch-all.address")
                            && !r.settings().containsKey("catch-all.address");
                    vsSecrets(name, body);
                    String missing = settings.entrySet().stream()
                            .filter(e -> (e.getKey().endsWith(".path") && e.getValue().startsWith("/missing"))
                                    || e.getValue().equals("10.66.0.0/24")) // stored, but not applied
                            .map(e -> e.getKey() + ": cannot read " + e.getValue()).findFirst().orElse(null);
                    if (missing != null) { // stored, but this server cannot open the store: not applied
                        FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + put(name, settings)
                                + ",\"applied\":false,\"refused\":" + FakeServerApi.q(missing) + "}");
                        return;
                    }
                    written(exchange, 200, name, put(name, settings), added);
                }
            }
            case "DELETE" -> {
                Row r = ROWS.get(name);
                if (r == null) {
                    FakeServerApi.respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch == null ? null : ifMatch.replace("\"", ""))) {
                    FakeServerApi.respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    ROWS.remove(name);
                    FakeServerApi.respond(exchange, 204, "");
                }
            }
            default -> FakeServerApi.respond(exchange, 405, "{\"error\":\"method\"}");
        }
    }

    /** 422 for a port {@code default} or harbour has, as the server names it. */
    static boolean refused(HttpExchange exchange, Map<String, String> settings) throws IOException {
        for (Map.Entry<String, String> e : settings.entrySet()) { // as the server's write check names a setting
            String host = e.getValue().replaceFirst(":[0-9]+$", ""); // as the server reads host[:port]
            if (e.getKey().endsWith(".address") && host.endsWith(".invalid")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":" + FakeServerApi.q(e.getKey()) + ",\"message\":"
                        + FakeServerApi.q("unknown host " + host) + "}]");
                return true;
            }
            if (e.getKey().startsWith("auth.pool.") && e.getValue().equals("10.20.64.0/24")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":" + FakeServerApi.q(e.getKey()) + ",\"message\":"
                        + FakeServerApi.q("10.20.64.10 is in pool vpn of default too; two pools would give it out twice") + "}]");
                return true;
            }
        }
        for (String taken : List.of("1812", "1813", "21812", "21813")) {
            for (Map.Entry<String, String> e : settings.entrySet()) {
                if (e.getKey().endsWith(".port") && e.getValue().equals(taken)) {
                    FakeServerApi.respond(exchange, 422, "[{\"field\":" + FakeServerApi.q(e.getKey()) + ",\"message\":"
                            + FakeServerApi.q("UDP port " + taken + " is already taken by " + (taken.startsWith("218")
                                    ? "virtual-server.harbour." + (taken.endsWith("2") ? "auth" : "accounting") + ".port"
                                    : (taken.endsWith("2") ? "server.auth.port" : "server.listen.port"))) + "}]");
                    return true;
                }
            }
        }
        return false;
    }

    static void written(HttpExchange exchange, int status, String name, long version, boolean secret)
            throws IOException {
        FakeServerApi.respond(exchange, status, "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + version + ",\"applied\":true"
                + (secret ? ",\"secret\":" + FakeServerApi.q(SECRET) : "") + "}");
    }

    static final String ROTATED_TOKEN = "rotated-api-token-0123456789abcdef";
}
