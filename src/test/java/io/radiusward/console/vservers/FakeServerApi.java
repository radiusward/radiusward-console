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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A RADIUS server's {@code /virtual-servers} for the console's tests: {@code default} and {@code harbour} from its
 * file, and rows of its configuration database that the write API (V6c) creates, replaces and deletes with
 * {@code If-Match}, refusing a taken port (422) and a stale version (412) as the server does.
 */
public class FakeServerApi implements QuarkusTestResourceLifecycleManager {

    static final String TOKEN = "a-config-token-of-16";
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
    private static void vsSecrets(String name, String body) {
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

    /** A NAS entry of the configuration database (ADR 0075): settings, the names of its secrets, version. */
    record NasRow(Map<String, String> settings, java.util.Set<String> secrets, long version) {}

    static final Map<String, NasRow> NAS = new ConcurrentHashMap<>();
    /** Every NAS write as it came: method, path, If-Match and body. */
    static final List<String> NAS_WRITES = new CopyOnWriteArrayList<>();

    /** The devices' queries and writes (ADR 0077), as "GET hotel state=new&q=dc" or "PUT hotel dca6329e11fe {...}". */
    static final List<String> DEVICE_CALLS = new CopyOnWriteArrayList<>();
    /** Ports a row moved away from that still drain, by virtual server. */
    static final Map<String, Integer> DRAINING = new ConcurrentHashMap<>();
    /** Every write as it came: method, path, If-Match and body. */
    static final List<String> WRITES = new CopyOnWriteArrayList<>();

    private static final AtomicLong VERSIONS = new AtomicLong(1);

    // JSON by hand: this runs on the JDK server's threads, where Vert.x JSON cannot start outside Quarkus' class loader

    private HttpServer server;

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
        long version = VERSIONS.incrementAndGet();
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
                ports.append(ports.isEmpty() ? "" : ",").append("{\"socket\":").append(q(st[0]))
                        .append(",\"transport\":").append(q(st[1]))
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
        r.settings().forEach((k, v) -> settings.append(settings.isEmpty() ? "" : ",").append(q(k)).append(':')
                .append(q(k.endsWith("password") ? "(hidden)" : v)));
        boolean catchAll = r.settings().containsKey("catch-all.address");
        return "{\"name\":" + q(name) + ",\"source\":\"database\",\"host\":"
                + q(r.settings().getOrDefault("listen.host", "0.0.0.0")) + ",\"ports\":[" + ports
                + "],\"unknownNas\":0,\"nas\":[" + (catchAll ? "{\"name\":" + q(name + "-catch-all") + (PREVIOUS_UNTIL.containsKey(name)
                        ? ",\"previousSecret\":{\"until\":" + q(PREVIOUS_UNTIL.get(name)) + ",\"accepted\":true,"
                                + "\"withPrevious\":8310,\"withCurrent\":1240}" : "") + "}" : "")
                + "],\"authentication\":" + (r.settings().containsKey("auth.stores")
                        ? "{\"settings\":\"own\",\"stores\":[" + q(r.settings().get("auth.stores")) + "],\"pools\":["
                                + String.join(",", java.util.Arrays.stream(r.settings().getOrDefault("auth.pools", "")
                                        .split(",")).map(String::trim).filter(x -> !x.isEmpty()).map(FakeServerApi::q)
                                        .toList()) + "],\"counters\":["
                                + String.join(",", java.util.Arrays.stream(r.settings().getOrDefault("auth.counters", "")
                                        .split(",")).map(String::trim).filter(x -> !x.isEmpty()).map(FakeServerApi::q)
                                        .toList()) + "]},"
                        : "{\"settings\":\"default\",\"stores\":[\"users\"]},")
                + "\"proxy\":{\"settings\":\"" + (r.settings().containsKey("proxy.enabled") ? "own" : "none")
                + "\",\"realms\":[" + String.join(",", r.settings().entrySet().stream()
                        .filter(e -> e.getKey().matches("realm\\.[^.]+\\.name")).map(e -> q(e.getValue())).toList())
                + "]},\"version\":" + r.version() + ",\"settings\":{"
                + settings + "},\"secrets\":[" + String.join(",", VS_SECRETS.getOrDefault(name, new java.util.TreeSet<>())
                        .stream().map(FakeServerApi::q).toList()) + "]" + (catchAll ? ",\"catchAll\":{\"entry\":" + q(name + "-catch-all") + ",\"previousUntil\":"
                        + (PREVIOUS_UNTIL.containsKey(name) ? q(PREVIOUS_UNTIL.get(name)) : "null") + "}" : "")
                + ",\"servers\":[{\"server\":1,\"transport\":\"udp\",\"address\":\"0.0.0.0\",\"port\":"
                + r.settings().entrySet().stream().filter(e -> e.getKey().endsWith(".port")).map(Map.Entry::getValue)
                        .findFirst().orElse("0")
                + ",\"state\":\"listening\",\"stale\":false}]}"; // a virtual server without UDP reports its others
    }

    /** The file's entries: hotel and lobby-aps of harbour, core of default. */
    private static String fileEntries() {
        // what each sent since start (ADR 0075): core lately, hotel three hours ago (silent)
        return "{\"name\":\"core\",\"source\":\"file\",\"virtualServer\":\"default\",\"applied\":true,"
                + "\"activity\":{\"access\":120,\"accounting\":300,\"accepted\":100,\"rejected\":20,\"lastSeen\":"
                + q(java.time.Instant.now().minusSeconds(30).toString()) + ",\"lastFrom\":\"10.8.0.12\"},"
                + "\"settings\":{\"address\":\"10.8.0.0/24\"},\"secrets\":[\"secret\"]},"
                + "{\"name\":\"hotel\",\"source\":\"file\",\"virtualServer\":\"harbour\",\"applied\":true,"
                + "\"activity\":{\"access\":5,\"accounting\":0,\"accepted\":5,\"rejected\":0,\"lastSeen\":"
                + q(java.time.Instant.now().minusSeconds(3 * 3600).toString()) + "},"
                + "\"settings\":{\"address\":\"81.2.69.160/29\",\"identity\":\"called-station-id\","
                + "\"virtual-server\":\"harbour\"},\"secrets\":[\"secret\"]}";
    }

    private static String nasEntry(String name, NasRow r) {
        StringBuilder settings = new StringBuilder();
        r.settings().forEach((k, v) -> settings.append(settings.isEmpty() ? "" : ",").append(q(k)).append(':').append(q(v)));
        StringBuilder secrets = new StringBuilder();
        new java.util.TreeSet<>(r.secrets()).forEach(k -> secrets.append(secrets.isEmpty() ? "" : ",").append(q(k)));
        return "{\"name\":" + q(name) + ",\"source\":\"database\",\"virtualServer\":"
                + q(r.settings().getOrDefault("virtual-server", "default")) + ",\"version\":" + r.version()
                + ",\"applied\":true,\"activity\":{\"access\":0,\"accounting\":0,\"accepted\":0,\"rejected\":0},"
                + "\"settings\":{" + settings + "},\"secrets\":[" + secrets + "]}"; // never heard from
    }

    /**
     * {@code /nas-clients/{name}/devices} (ADR 0077) for hotel, harbour's catch-all of access points: one of each
     * state, a silent one, one never heard from, guests, and a rotation under way; filtered by state as the servers do.
     * Writes are recorded; the name "refused-name" is refused as the servers refuse a name (422).
     */
    private static void devices(HttpExchange exchange, String method, String entry, String mac) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String query = exchange.getRequestURI().getQuery();
        DEVICE_CALLS.add(method + " " + entry + " " + (mac != null ? mac + " " : "") + (method.equals("GET")
                ? (query == null ? "" : query) : body));
        if (!entry.equals("hotel")) {
            respond(exchange, 409, "{\"error\":\"" + entry + " does not tell its devices apart by MAC: its identity has"
                    + " no called-station-id\"}");
            return;
        }
        if (!method.equals("GET")) {
            if (body.contains("refused-name")) {
                respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"a name of at most 64 characters, without"
                        + " control characters\"}]");
            } else if (method.equals("DELETE")) {
                if ("ffffffffffff".equals(mac)) {
                    respond(exchange, 404, "{\"error\":\"no such device registered or blocked\"}");
                } else {
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                }
            } else {
                respond(exchange, 200, "{\"nas\":\"hotel\",\"devices\":[]}");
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
            out.append(out.isEmpty() ? "" : ",").append("{\"mac\":").append(q(d[0])).append(",\"state\":")
                    .append(q(d[1])).append(",\"name\":").append(q(d[2]));
            if (ago >= 0) {
                out.append(",\"firstSeen\":").append(q(now.minusSeconds(ago + 86_400).toString()))
                        .append(",\"lastSeen\":").append(q(now.minusSeconds(ago).toString()))
                        .append(",\"lastFrom\":\"81.2.69.161\",\"access\":30,\"accounting\":90,\"accepted\":29,")
                        .append("\"rejected\":1,\"refused\":").append(d[6]).append(",\"guests\":").append(d[4]);
                if (!d[5].isEmpty()) {
                    out.append(",\"secret\":").append(q(d[5]));
                }
            }
            out.append("}");
        }
        respond(exchange, 200, "{\"nas\":\"hotel\",\"unknown\":\"allow\",\"devices\":[" + out + "],"
                + "\"counts\":{\"blocked\":1,\"new\":1,\"registered\":3,\"silent\":1},\"max\":4096,"
                + "\"notListed\":0,\"rotation\":{\"since\":" + q(now.minusSeconds(600).toString()) + ",\"until\":"
                + q(now.plusSeconds(86_000).toString()) + "}}");
    }

    /** {@code /nas-clients} as ADR 0075 has it, refusing an address that is not one (422) and a stale version (412). */
    private static void nas(HttpExchange exchange) throws IOException {
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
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
                respond(exchange, 200, "{\"nasClients\":[" + all + "]}");
            } else if (name.equals("_unknown")) { // ADR 0075: senders that are no entry
                respond(exchange, 200, "{\"unknown\":[{\"address\":\"10.0.6.33\",\"virtualServer\":\"harbour\","
                        + "\"kind\":\"Access-Request\",\"requests\":11,\"lastSeen\":"
                        + q(java.time.Instant.now().minusSeconds(120).toString()) + ",\"nasIdentifier\":\"access-sw-15\"},"
                        + "{\"address\":\"198.51.100.77\",\"virtualServer\":\"default\",\"kind\":\"Accounting-Request\","
                        + "\"requests\":2,\"lastSeen\":" + q(java.time.Instant.now().minusSeconds(2460).toString())
                        + ",\"nasIdentifier\":\"\"}],\"unknownIpv6\":3}");
            } else if (NAS.containsKey(name)) {
                respond(exchange, 200, nasEntry(name, NAS.get(name)));
            } else if (name.equals("hotel")) {
                respond(exchange, 200, fileEntries().substring(fileEntries().indexOf("{\"name\":\"hotel\"")));
            } else {
                respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
            }
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String ifMatch = exchange.getRequestHeaders().getFirst("If-Match");
        NAS_WRITES.add(method + " " + path + " " + ifMatch + " " + body);
        Map<String, String> settings = settings(body);
        String generate = field(body, "generate");
        java.util.Set<String> made = new java.util.TreeSet<>();
        if (generate != null) {
            for (String k : generate.split(",")) {
                if (!k.isBlank()) {
                    made.add(k.trim());
                }
            }
        }
        if ((method.equals("POST") || method.equals("PUT")) && "nope".equals(settings.get("address"))) {
            respond(exchange, 422, "[{\"field\":\"address\",\"message\":\"expected an IPv4 address or CIDR range\"}]");
            return;
        }
        switch (method) {
            case "POST" -> {
                String n = field(body, "name");
                if (NAS.containsKey(n) || n.equals("hotel") || n.equals("core")) {
                    respond(exchange, 409, "{\"error\":\"NAS entry " + n + " exists already\"}");
                    return;
                }
                long v = VERSIONS.incrementAndGet();
                NAS.put(n, new NasRow(settings, made, v));
                respond(exchange, 201, written(n, v, made));
            }
            case "PUT" -> {
                NasRow r = NAS.get(name);
                if (r == null) {
                    respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch)) {
                    respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    java.util.Set<String> secrets = new java.util.TreeSet<>(r.secrets());
                    secrets.addAll(made);
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([a-z.]+)\":null").matcher(body);
                    while (m.find()) {
                        secrets.remove(m.group(1));
                    }
                    long v = VERSIONS.incrementAndGet();
                    NAS.put(name, new NasRow(settings, secrets, v));
                    respond(exchange, 200, written(name, v, made));
                }
            }
            case "DELETE" -> {
                NasRow r = NAS.get(name);
                if (r == null) {
                    respond(exchange, 404, "{\"error\":\"no such NAS entry\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch)) {
                    respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    NAS.remove(name);
                    respond(exchange, 204, "");
                }
            }
            default -> respond(exchange, 405, "{\"error\":\"method\"}");
        }
    }

    /** The secret the fake makes for {@code key}. */
    static String made(String key) {
        return key.equals("secret") ? "nas-secret-0123456789abcdefghij" : "tacacs-key-0123456789abcdefghij";
    }

    private static String written(String name, long version, java.util.Set<String> made) {
        StringBuilder secrets = new StringBuilder();
        made.forEach(k -> secrets.append(secrets.isEmpty() ? "" : ",").append(q(k)).append(':').append(q(made(k))));
        return "{\"name\":" + q(name) + ",\"version\":" + version
                + (made.isEmpty() ? "" : ",\"secrets\":{" + secrets + "}") + ",\"applied\":true}";
    }

    private static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The {@code "key":"value"} pairs of a request's flat {@code settings} object. */
    private static Map<String, String> settings(String body) {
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

    private static String field(String body, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + key + "\":\"([^\"]*)\"").matcher(body);
        return m.find() ? m.group(1) : null;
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
        server.createContext("/virtual-servers", exchange -> {
            try {
                handle(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        server.createContext("/proxy", exchange -> {
            try {
                network(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        server.createContext("/pools", exchange -> {
            try {
                network(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        server.createContext("/certificates", exchange -> {
            try {
                certificates(exchange);
            } catch (RuntimeException e) {
                respond(exchange, 500, "{\"error\":\"" + e + "\"}");
            }
        });
        server.createContext("/tacacs/", exchange -> {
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
        server.createContext("/trace", exchange -> { // ADR 0052, amended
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
        server.createContext("/sinks", exchange -> {
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            String sinks = SINKS.get();
            respond(exchange, sinks == null ? 404 : 200, sinks == null ? "{\"error\":\"not found\"}" : sinks);
        });
        server.createContext("/loaded", exchange -> {
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                return;
            }
            respond(exchange, 200, LOADED.get());
        });
        server.createContext("/coa", exchange -> {
            try {
                if (!("Bearer " + COA_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
                    return;
                }
                String query = exchange.getRequestURI().getQuery();
                COA_CALLS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + "?" + query);
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                COA_BODIES.add(body);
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
        server.createContext("/users", FakeServerApi::users); // ADR 0083
        server.createContext("/nas-clients", exchange -> {
            try {
                nas(exchange);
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

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String[] parts = path.split("/"); // "", "virtual-servers", name, ...
        String name = parts.length > 2 ? parts[2] : null;
        if (method.equals("POST") && path.endsWith("/login-test")) { // V5g: decided, nothing leased or logged
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            LOGIN_TESTS.add(name + " " + body);
            boolean right = body.contains("\"user\":\"nemo\"") && body.contains("\"password\":\"arctangent\"");
            respond(exchange, 200, right
                    ? "{\"virtualServer\":" + q(name) + ",\"user\":\"nemo\",\"decision\":\"Access-Accept\",\"reason\":\"\","
                            + "\"steps\":[\"request: User-Name = nemo, User-Password = <16 bytes>\",\"user found in store local\","
                            + "\"address from pool staff: not leased in a test\","
                            + "\"reply: Session-Timeout = 3600, Tunnel-Private-Group-Id = 100\"]}"
                    : "{\"virtualServer\":" + q(name) + ",\"user\":\"x\",\"decision\":\"Access-Reject\","
                            + "\"reason\":\"wrong password\",\"steps\":[\"request: User-Name = x\","
                            + "\"credentials or method rejected\"]}");
            return;
        }
        if (method.equals("POST") && path.endsWith("/store-check")) { // V6f: nothing stored
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            STORE_CHECKS.add(name + " " + body);
            String p = settings(body).getOrDefault("path", "");
            respond(exchange, 200, p.startsWith("/missing")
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
                respond(exchange, 200, "{\"transports\":{\"auth\":true,\"radsec\":false,\"dtls\":true,\"tcp\":false,"
                        + "\"tacacs\":" + TACACS.get() + "},\"virtualServers\":[" + listed + "]}");
            } else if (name.equals("harbour") && parts.length == 3) {
                respond(exchange, 200, harbour());
            } else if (name.equals("default") && parts.length == 3) {
                respond(exchange, 200, DEFAULT);
            } else if (ROWS.containsKey(name) && parts.length == 3) {
                respond(exchange, 200, row(name, ROWS.get(name)));
            } else if (ROWS.containsKey(name) && path.endsWith("/impact")) {
                Row r = ROWS.get(name);
                StringBuilder ports = new StringBuilder();
                r.settings().forEach((k, v) -> {
                    if (k.endsWith(".port")) {
                        ports.append(ports.isEmpty() ? "" : ",").append(q(v + "/udp"));
                    }
                });
                String nas = r.settings().containsKey("catch-all.address") ? q(name + "-catch-all") : "";
                respond(exchange, 200, "{\"name\":" + q(name) + ",\"source\":\"database\",\"nasEntries\":[" + nas
                        + "],\"ports\":[" + ports + "],\"requests\":12}");
            } else {
                respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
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
                        respond(exchange, 409, "{\"error\":\"virtual server " + name + " has no catch-all secret\"}");
                    } else if (PREVIOUS_UNTIL.containsKey(name)) {
                        respond(exchange, 409, "{\"error\":\"virtual server " + name + ": the previous secret is accepted"
                                + " until " + PREVIOUS_UNTIL.get(name) + "; end that overlap first\"}");
                    } else {
                        String until = body.contains("\"0s\"") ? null : "2099-01-02T03:04:00Z";
                        if (until != null) {
                            PREVIOUS_UNTIL.put(name, until);
                        }
                        respond(exchange, 200, "{\"name\":" + q(name) + ",\"version\":" + r.version() + ",\"secret\":"
                                + q(ROTATED) + (until == null ? "" : ",\"previousUntil\":" + q(until)) + ",\"applied\":true}");
                    }
                    return;
                }
                if (path.endsWith("/api-token/rotate")) { // ADR 0074, V4c amended
                    Row r = ROWS.get(name);
                    java.util.Set<String> secrets = VS_SECRETS.computeIfAbsent(name, k -> new java.util.TreeSet<>());
                    if (r == null) {
                        respond(exchange, 409, "{\"error\":\"virtual server " + name + " is defined in the configuration"
                                + " file: its API token is set there\"}");
                    } else if (secrets.contains("api.token.previous")) {
                        respond(exchange, 409, "{\"error\":\"virtual server " + name + ": its previous API token is"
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
                        respond(exchange, 200, "{\"name\":" + q(name) + ",\"version\":" + r.version() + ",\"token\":"
                                + q(ROTATED_TOKEN) + ",\"previousUntil\":" + (until == null ? "null" : q(until)) + "}");
                    }
                    return;
                }
                if (path.endsWith("/api-token/end-overlap")) {
                    VS_SECRETS.getOrDefault(name, new java.util.TreeSet<>()).remove("api.token.previous");
                    Row r = ROWS.get(name);
                    if (r != null) {
                        r.settings().remove("api.token.previous.until");
                    }
                    respond(exchange, 200, "{\"name\":" + q(name) + ",\"previousUntil\":null}");
                    return;
                }
                if (path.endsWith("/secret/end-overlap")) {
                    PREVIOUS_UNTIL.remove(name);
                    respond(exchange, 200, "{\"name\":" + q(name) + ",\"previous\":null}");
                    return;
                }
                if (path.endsWith("/close")) {
                    if (DRAINING.remove(name) == null) {
                        respond(exchange, 409, "{\"error\":\"no such port to close\"}");
                    } else {
                        respond(exchange, 204, "");
                    }
                    return;
                }
                String n = field(body, "name");
                Map<String, String> settings = settings(body);
                if (ROWS.containsKey(n) || n.equals("harbour") || n.equals("default")) {
                    respond(exchange, 409, "{\"error\":\"virtual server " + n + " exists already\"}");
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
                    respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
                } else if (ifMatch == null) {
                    respond(exchange, 428, "{\"error\":\"If-Match required\"}");
                } else if (!ifMatch.replace("\"", "").equals(Long.toString(r.version()))) {
                    respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    Map<String, String> settings = settings(body);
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
                        respond(exchange, 200, "{\"name\":" + q(name) + ",\"version\":" + put(name, settings)
                                + ",\"applied\":false,\"refused\":" + q(missing) + "}");
                        return;
                    }
                    written(exchange, 200, name, put(name, settings), added);
                }
            }
            case "DELETE" -> {
                Row r = ROWS.get(name);
                if (r == null) {
                    respond(exchange, 404, "{\"error\":\"no such virtual server\"}");
                } else if (!Long.toString(r.version()).equals(ifMatch == null ? null : ifMatch.replace("\"", ""))) {
                    respond(exchange, 412, "{\"error\":\"changed since\"}");
                } else {
                    ROWS.remove(name);
                    respond(exchange, 204, "");
                }
            }
            default -> respond(exchange, 405, "{\"error\":\"method\"}");
        }
    }

    /** 422 for a port {@code default} or harbour has, as the server names it. */
    private static boolean refused(HttpExchange exchange, Map<String, String> settings) throws IOException {
        for (Map.Entry<String, String> e : settings.entrySet()) { // as the server's write check names a setting
            String host = e.getValue().replaceFirst(":[0-9]+$", ""); // as the server reads host[:port]
            if (e.getKey().endsWith(".address") && host.endsWith(".invalid")) {
                respond(exchange, 422, "[{\"field\":" + q(e.getKey()) + ",\"message\":"
                        + q("unknown host " + host) + "}]");
                return true;
            }
            if (e.getKey().startsWith("auth.pool.") && e.getValue().equals("10.20.64.0/24")) {
                respond(exchange, 422, "[{\"field\":" + q(e.getKey()) + ",\"message\":"
                        + q("10.20.64.10 is in pool vpn of default too; two pools would give it out twice") + "}]");
                return true;
            }
        }
        for (String taken : List.of("1812", "1813", "21812", "21813")) {
            for (Map.Entry<String, String> e : settings.entrySet()) {
                if (e.getKey().endsWith(".port") && e.getValue().equals(taken)) {
                    respond(exchange, 422, "[{\"field\":" + q(e.getKey()) + ",\"message\":"
                            + q("UDP port " + taken + " is already taken by " + (taken.startsWith("218")
                                    ? "virtual-server.harbour." + (taken.endsWith("2") ? "auth" : "accounting") + ".port"
                                    : (taken.endsWith("2") ? "server.auth.port" : "server.listen.port"))) + "}]");
                    return true;
                }
            }
        }
        return false;
    }

    private static void written(HttpExchange exchange, int status, String name, long version, boolean secret)
            throws IOException {
        respond(exchange, status, "{\"name\":" + q(name) + ",\"version\":" + version + ",\"applied\":true"
                + (secret ? ",\"secret\":" + q(SECRET) : "") + "}");
    }

    /** Proxies of other virtual servers a test adds to every server's report: their JSON objects. */
    static final List<String> EXTRA_PROXIES = new CopyOnWriteArrayList<>();

    /** Pools a test adds to the pools report: their JSON objects. */
    static final List<String> EXTRA_POOLS = new CopyOnWriteArrayList<>();

    private static String extra(List<String> objects) {
        return objects.isEmpty() ? "" : "," + String.join(",", objects);
    }

    /** {@code GET /tacacs/rules} (ADR 0081): a test sets it; {@code null}: no rules file (404). */
    static final java.util.concurrent.atomic.AtomicReference<String> TACACS_RULES = new java.util.concurrent.atomic.AtomicReference<>();

    /** Every {@code POST /tacacs/check} body. */
    static final List<String> TACACS_CHECKS = new CopyOnWriteArrayList<>();

    /** What the servers report they loaded ({@code GET /loaded}, ADR 0080): a test sets it. */
    static final java.util.concurrent.atomic.AtomicReference<String> LOADED = new java.util.concurrent.atomic.AtomicReference<>(
            "{\"servers\":[],\"same\":{}}");

    /** The users of the writable store "staff" (ADR 0083), by name, as the API shows them; tests add and remove. */
    static final Map<String, io.vertx.core.json.JsonObject> USERS = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** Each write to /users: method, path, If-Match and body. */
    static final List<String> USER_WRITES = new CopyOnWriteArrayList<>();

    /** The password the fake generates. */
    static final String GENERATED = "Gen7-Pass-Word-Abcd";

    private static void users(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (path.equals("/users/stores")) {
            respond(exchange, 200, "{\"stores\":[{\"id\":\"staff\",\"name\":\"staff\",\"writable\":true,"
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
                            .put("groups", "VPN Users").put("enabled", false));
            if (path.equals("/users/directory/ad")) {
                respond(exchange, 200, new io.vertx.core.json.JsonObject().put("more", false).put("users", all).encode());
                return;
            }
            String who = path.substring("/users/directory/ad/".length());
            for (int i = 0; i < all.size(); i++) {
                if (all.getJsonObject(i).getString("name").equals(who)) {
                    respond(exchange, 200, all.getJsonObject(i).encode());
                    return;
                }
            }
            respond(exchange, 404, "{\"error\":\"no user\"}");
            return;
        }
        if (path.equals("/users/stores/staff/groups")) {
            io.vertx.core.json.JsonArray g = new io.vertx.core.json.JsonArray();
            USERS.values().stream().flatMap(u -> java.util.Arrays.stream(u.getString("groups", "").split(",\\s*")))
                    .filter(x -> !x.isBlank()).distinct().sorted().forEach(g::add);
            respond(exchange, 200, new io.vertx.core.json.JsonObject().put("groups", g).encode());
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
                        .forEach(list::add);
                respond(exchange, 200, new io.vertx.core.json.JsonObject().put("total", list.size()).put("users", list)
                        .encode());
                return;
            }
            io.vertx.core.json.JsonObject u = new io.vertx.core.json.JsonObject(body);
            String name = u.getString("name", "");
            if ("mac".equals(u.getString("logsInWith"))) { // as the servers keep it, in the store's mac.format
                if (DeviceLog.hex(name) == null) {
                    respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"a MAC address, in any notation\"}]");
                    return;
                }
                name = DeviceLog.hex(name);
                u.put("name", name);
            }
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._@:+-]{0,252}")) {
                respond(exchange, 422, "[{\"field\":\"name\",\"message\":\"letters, digits and . _ @ : + -, at most 253\"}]");
                return;
            }
            if (USERS.containsKey(name)) {
                respond(exchange, 409, "{\"error\":\"a user " + name + " exists already\"}");
                return;
            }
            boolean generated = "true".equals(u.getString("generatePassword"));
            USERS.put(name, shown(u, null, 1));
            respond(exchange, 201, "{\"name\":\"" + name + "\",\"version\":1" + (generated ? ",\"password\":\""
                    + GENERATED + "\"" : "") + "}");
            return;
        }
        String name = path.substring("/users/staff/".length());
        io.vertx.core.json.JsonObject was = USERS.get(name);
        if (was == null) {
            respond(exchange, 404, "{\"error\":\"no user " + name + "\"}");
            return;
        }
        switch (method) {
            case "GET" -> respond(exchange, 200, was.encode());
            case "PUT" -> {
                if (!String.valueOf(was.getLong("version")).equals(match)) {
                    respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                    return;
                }
                io.vertx.core.json.JsonObject u = new io.vertx.core.json.JsonObject(body).put("name", name);
                long v = was.getLong("version") + 1;
                boolean generated = "true".equals(u.getString("generatePassword"));
                USERS.put(name, shown(u, was, v));
                respond(exchange, 200, "{\"name\":\"" + name + "\",\"version\":" + v + (generated
                        ? ",\"password\":\"" + GENERATED + "\"" : "") + "}");
            }
            case "DELETE" -> {
                if (!String.valueOf(was.getLong("version")).equals(match)) {
                    respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                    return;
                }
                USERS.remove(name);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            }
            default -> respond(exchange, 405, "{}");
        }
    }

    /** Whether the servers also have the directory store "ad" (blocked in "staff"); tests that need it switch it on. */
    static final java.util.concurrent.atomic.AtomicBoolean WITH_DIRECTORY = new java.util.concurrent.atomic.AtomicBoolean();

    /** The groups of the store "staff", by name, as the API shows them. */
    static final Map<String, io.vertx.core.json.JsonObject> GROUPS = new java.util.concurrent.ConcurrentSkipListMap<>();

    private static void groups(HttpExchange exchange, String path, String method, String body, String match)
            throws IOException {
        if (path.equals("/users/groups/staff")) {
            if (method.equals("GET")) {
                io.vertx.core.json.JsonArray list = new io.vertx.core.json.JsonArray();
                GROUPS.values().forEach(list::add);
                respond(exchange, 200, new io.vertx.core.json.JsonObject().put("groups", list).encode());
                return;
            }
            io.vertx.core.json.JsonObject g = new io.vertx.core.json.JsonObject(body);
            String name = g.getString("name", "");
            if (!g.getString("vlan", "").isEmpty() && !g.getString("vlan").matches("[1-9]\\d{0,3}")) {
                respond(exchange, 422, "[{\"field\":\"vlan\",\"message\":\"a VLAN from 1 to 4094\"}]");
                return;
            }
            if (GROUPS.containsKey(name)) {
                respond(exchange, 409, "{\"error\":\"a group " + name + " exists already\"}");
                return;
            }
            GROUPS.put(name, g.put("members", 0L).put("version", 1L));
            respond(exchange, 201, "{\"name\":\"" + name + "\",\"version\":1}");
            return;
        }
        String name = path.substring("/users/groups/staff/".length());
        io.vertx.core.json.JsonObject was = GROUPS.get(name);
        if (was == null) {
            respond(exchange, 404, "{\"error\":\"no group " + name + "\"}");
            return;
        }
        if (method.equals("GET")) {
            respond(exchange, 200, was.encode());
            return;
        }
        if (!String.valueOf(was.getLong("version")).equals(match)) {
            respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
            return;
        }
        if (method.equals("DELETE")) {
            GROUPS.remove(name);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        long v = was.getLong("version") + 1;
        GROUPS.put(name, new io.vertx.core.json.JsonObject(body).put("name", name).put("members",
                was.getLong("members")).put("version", v));
        respond(exchange, 200, "{\"name\":\"" + name + "\",\"version\":" + v + "}");
    }

    /** A user written, as GET then shows it: the password's kind, never the password. */
    private static io.vertx.core.json.JsonObject shown(io.vertx.core.json.JsonObject u, io.vertx.core.json.JsonObject was,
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
    static final String ROTATED_TOKEN = "rotated-api-token-0123456789abcdef";
    static final List<String> COA_CALLS = new CopyOnWriteArrayList<>();
    static final List<String> COA_BODIES = new CopyOnWriteArrayList<>();

    /** Every lease search asked: its query (S13). */
    static final List<String> LEASE_SEARCHES = new CopyOnWriteArrayList<>();

    static String home(String name, String host, int port, String transport, boolean alive, long rtt,
            long requests, long accepted, long rejected) {
        return "{\"name\":" + q(name) + ",\"host\":" + q(host) + ",\"port\":" + port + ",\"transport\":" + q(transport)
                + ",\"discovered\":" + name.startsWith("discovered:") + ",\"coa\":" + name.equals("rad1") + ",\"alive\":"
                + alive + ",\"drained\":" + DRAINED.contains(name) + (rtt > 0 ? ",\"roundTripMillis\":" + rtt
                        + ",\"lastAnswer\":\"2026-12-20T10:01:30Z\"" : "")
                + ",\"counts\":{\"requests\":" + requests
                + ",\"accepted\":" + accepted + ",\"rejected\":" + rejected + ",\"challenged\":0,\"resent\":0,"
                + "\"timeouts\":" + (name.equals("uni") ? 41 : 0) + ",\"invalid\":0}}";
    }

    /** Home servers drained (ADR 0079), as the servers report them; the tests' drain and resume change it. */
    static final java.util.Set<String> DRAINED = ConcurrentHashMap.newKeySet();

    /** How a realm no entry names is decided: {@code local} or {@code reject}. */
    static volatile String unknownRealms = "local";

    /** The operations asked of /proxy and /pools: "drain uni", "release vpn 10.20.64.31 default". */
    static final List<String> NETWORK_CALLS = new CopyOnWriteArrayList<>();

    /** One proxy of default and staff-vpn, as server {@code id} reports it; on server 2 rad2 does not answer. */
    private static String proxyOf(int id) {
        return "{\"virtualServers\":[\"default\",\"staff-vpn\"],\"timeoutMillis\":3000,\"retries\":2,"
                + "\"deadAfterMillis\":30000,\"statusIntervalMillis\":10000,\"inner\":false,\"unknownRealms\":"
                + q(unknownRealms) + ",\"localRealms\":[\"example.org\"],\"realms\":["
                + "{\"name\":\"partner.example\",\"discover\":false,\"strip\":false,\"pool\":\"partner-pool\","
                + "\"preProxyRemove\":[],\"preProxyAdd\":\"Operator-Name = \\\"1example.org\\\"\",\"postProxyRemove\":"
                + "[\"Tunnel-Type\",\"Tunnel-Medium-Type\",\"Tunnel-Private-Group-Id\",\"Filter-Id\"]},"
                + "{\"name\":\"uni.example.edu\",\"discover\":false,\"strip\":true,\"pool\":\"uni-pool\","
                + "\"preProxyRemove\":[],\"postProxyRemove\":[]},"
                + "{\"name\":\"roaming.example\",\"discover\":true,\"strip\":false,\"preProxyRemove\":[],"
                + "\"postProxyRemove\":[]}],"
                + "\"pools\":[{\"name\":\"partner-pool\",\"type\":\"load-balance\",\"servers\":[\"rad1\",\"rad2\"]},"
                + "{\"name\":\"uni-pool\",\"type\":\"failover\",\"servers\":[\"uni\"]}],\"homes\":["
                + home("rad1", "rad1.partner.example", 2083, "tls", true, 31, 10000, 9800, 200) + ","
                + home("rad2", "rad2.partner.example", 2083, "tls", id == 1, 44, 10000, 9800, 200) + ","
                + home("uni", "idp-radius.uni.example.edu", 1812, "udp", true, 212, 5000, 4800, 200) + ","
                + home("discovered:radsec-eu.roaming.example:2083", "radsec-eu.roaming.example", 2083, "tls", true, 58,
                        600, 590, 10)
                + "],\"discovered\":[{\"realm\":\"roaming.example\",\"keptSeconds\":1080,\"targets\":"
                + "[\"radsec-eu.roaming.example:2083\"]}]}";
    }

    private static void network(HttpExchange exchange) throws IOException {
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("POST")) {
            java.util.regex.Matcher home = java.util.regex.Pattern.compile("/proxy/homes/([^/]+)/(drain|resume)")
                    .matcher(path);
            java.util.regex.Matcher release = java.util.regex.Pattern
                    .compile("/pools/([^/]+)/leases/([^/]+)/release").matcher(path);
            if (home.matches()) {
                NETWORK_CALLS.add(home.group(2) + " " + home.group(1));
                if (home.group(1).equals("nope")) {
                    respond(exchange, 404, "{\"error\":\"no such home server\"}");
                    return;
                }
                if (home.group(2).equals("drain")) {
                    DRAINED.add(home.group(1));
                } else {
                    DRAINED.remove(home.group(1));
                }
                respond(exchange, 200, "{\"home\":" + q(home.group(1)) + ",\"drained\":" + home.group(2).equals("drain")
                        + "}");
            } else if (release.matches()) {
                String query = exchange.getRequestURI().getQuery();
                NETWORK_CALLS.add("release " + release.group(1) + " " + release.group(2) + " "
                        + (query == null ? "" : query));
                if (release.group(2).equals("10.20.64.17")) {
                    respond(exchange, 409, "{\"error\":\"10.20.64.17 is in use by an open session: Disconnect ends"
                            + " the session, and its Stop frees the address\"}");
                } else {
                    respond(exchange, 200, "{\"pool\":" + q(release.group(1)) + ",\"released\":true}");
                }
            } else {
                respond(exchange, 404, "{\"error\":\"not found\"}");
            }
            return;
        }
        if (path.equals("/proxy")) {
            respond(exchange, 200, "{\"servers\":[{\"serverId\":1,\"self\":true,\"stale\":false,\"proxies\":["
                    + proxyOf(1) + extra(EXTRA_PROXIES) + "]},{\"serverId\":2,\"self\":false,\"stale\":false,"
                    + "\"updatedAt\":\"2026-12-20T10:02:00Z\",\"proxies\":[" + proxyOf(2) + extra(EXTRA_PROXIES) + "]}]}");
        } else if (path.equals("/pools")) {
            respond(exchange, 200, "{\"pools\":[{\"name\":\"vpn\",\"virtualServers\":[\"default\",\"staff-vpn\"],"
                    + "\"ranges\":[\"10.20.64.10-10.20.79.250\"],\"attribute\":\"Framed-IP-Address\",\"size\":4081,"
                    + "\"leaseSeconds\":300,\"whenEmpty\":\"reject\",\"sessions\":true,\"inUse\":3500},"
                    + "{\"name\":\"campus-v6\",\"virtualServers\":[\"default\"],\"ranges\":[],\"prefix\":"
                    + "\"2001:db8:40::/48\",\"length\":64,\"attribute\":\"Delegated-IPv6-Prefix\",\"size\":65536,"
                    + "\"leaseSeconds\":300,\"whenEmpty\":\"accept\",\"sessions\":true,\"inUse\":6120}"
                    + extra(EXTRA_POOLS) + "]}");
        } else if (path.equals("/pools/vpn/leases")) {
            String query = exchange.getRequestURI().getQuery();
            String qq = query == null ? "" : java.net.URLDecoder.decode(query.replaceAll(".*q=([^&]*).*", "$1"),
                    StandardCharsets.UTF_8);
            LEASE_SEARCHES.add(qq);
            String all = "{\"address\":\"10.20.64.17\",\"user\":\"d.silva\",\"device\":\"aa-bb-cc-00-00-01\","
                    + "\"nas\":\"10.0.0.2\",\"virtualServer\":\"staff-vpn\",\"since\":\"2026-12-20T08:12:00Z\"}";
            String other = "{\"address\":\"10.20.64.31\",\"user\":\"i.novak\",\"device\":\"aa-bb-cc-00-00-02\","
                    + "\"heldUntil\":\"2026-12-20T09:45:00Z\"}";
            String list = qq.isEmpty() ? all + "," + other : qq.contains("novak") ? other : "";
            respond(exchange, 200, "{\"pool\":\"vpn\",\"leases\":[" + list + "]}");
        } else {
            respond(exchange, 404, "{\"error\":\"no such pool\"}");
        }
    }

    /** A stored certificate (ADR 0076): its kind, its certificate's JSON, the settings naming it, its version. */
    record CertRow(String kind, String certificate, String usedBy, long version) {}

    /** The stored certificates, by name; tests add and remove. */
    static final Map<String, CertRow> CERTS = new ConcurrentHashMap<>();

    /** Every certificate write: method, name, body (a key included: the test checks it is sent once). */
    static final List<String> CERT_WRITES = new CopyOnWriteArrayList<>();

    /** One certificate as the servers report it, valid until {@code days} from now. */
    static String cert(String cn, String issuer, String sha, long days, boolean ca) {
        java.time.Instant now = java.time.Instant.now();
        return "{\"subject\":" + q("CN=" + cn) + ",\"issuer\":" + q("CN=" + issuer) + ",\"keyType\":\"EC\",\"keyBits\":256,"
                + "\"ca\":" + ca + ",\"serial\":\"4F:1A:9C\",\"sha256\":" + q(sha) + ",\"notBefore\":"
                + q(now.minus(java.time.Duration.ofDays(365 - days)).toString()) + ",\"notAfter\":"
                + q(now.plus(java.time.Duration.ofDays(days)).plusSeconds(3600).toString()) + ",\"names\":["
                + (ca ? "" : q("DNS:" + cn)) + "],\"uses\":[" + (ca ? "" : "\"1.3.6.1.5.5.7.3.1\"") + "]}";
    }

    static final String GUEST_SHA = "AA:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:01";
    static final String OLD_GUEST_SHA = "BB:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:02";
    static final String RADSEC_SHA = "CC:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:03";

    /** The fixture: harbour names a stored certificate and CA; default's are files. */
    static void certificatesFixture() {
        CERTS.clear();
        CERT_WRITES.clear();
        CERTS.put("guest.harbour", new CertRow("server", cert("guest.harbour.example", "Harbour Issuing CA", GUEST_SHA, 79,
                false), "{\"virtualServer\":\"harbour\",\"setting\":\"radsec.certificate\"}", 5));
        CERTS.put("harbour-devices", new CertRow("ca", cert("Harbour Devices CA", "Harbour Devices CA",
                "DD:01", 900, true), "{\"virtualServer\":\"harbour\",\"setting\":\"radsec.ca\"}", 6));
    }

    private static String storedJson(String name, CertRow r) {
        return "{\"name\":" + q(name) + ",\"kind\":" + q(r.kind()) + ",\"version\":" + r.version()
                + ",\"changedAt\":\"2026-12-20T10:00:00Z\",\"changedBy\":\"config.api.token\",\"problems\":[],"
                + "\"usedBy\":[" + r.usedBy() + "],\"endsAtRoot\":" + "ca".equals(r.kind()) + ",\"warnings\":[],"
                + "\"certificates\":[" + r.certificate() + "]}";
    }

    private static String loadedJson() {
        String radsec = "{\"use\":\"radsec\",\"family\":\"radsec\",\"virtualServer\":\"default\","
                + "\"certificate\":\"/etc/radiusward/tls/radsec.pem\",\"key\":\"/etc/radiusward/tls/radsec.key\","
                + "\"ca\":\"/etc/radiusward/tls/devices.pem\","
                + "\"revocation\":\"none\",\"softFail\":false,\"reloads\":0,\"reloadFailures\":0,\"chain\":["
                + cert("radius.example.org", "Example Issuing CA 2", RADSEC_SHA, 9, false) + "],\"trusted\":["
                + cert("Corp Device CA", "Example Root CA", "EE:01", 1600, true) + "]}";
        String harbour = "{\"use\":\"radsec:harbour\",\"family\":\"radsec\",\"virtualServer\":\"harbour\","
                + "\"certificate\":\"db:guest.harbour\",\"ca\":\"db:harbour-devices\",\"revocation\":\"crl\","
                + "\"softFail\":false,\"crlNextUpdate\":" + q(java.time.Instant.now().plusSeconds(18 * 3600).toString())
                + ",\"reloads\":1,\"reloadFailures\":0,\"chain\":[" + cert("guest.harbour.example",
                        "Harbour Issuing CA", GUEST_SHA, 79, false) + "],\"trusted\":[" + cert("Harbour Devices CA",
                        "Harbour Devices CA", "DD:01", 900, true) + "]}";
        String harbourOld = harbour.replace(GUEST_SHA, OLD_GUEST_SHA).replace("\"reloadFailures\":0",
                "\"reloadFailures\":1,\"lastError\":\"radsec.key: is not the key of the certificate\","
                        + "\"lastErrorAt\":\"2026-12-20T10:01:00Z\"");
        String eap = "{\"use\":\"eap\",\"family\":\"eap\",\"virtualServer\":\"default\","
                + "\"certificate\":\"/etc/radiusward/tls/eap.pem\",\"key\":\"/etc/radiusward/tls/eap.key\","
                + "\"ca\":\"/etc/radiusward/tls/users-ca.pem\",\"revocation\":\"none\",\"softFail\":false,\"reloads\":0,"
                + "\"reloadFailures\":0,\"chain\":[" + cert("radius.example.org", "Example Issuing CA 2", "EA:01", 200, false)
                + "],\"trusted\":[" + cert("Users CA", "Users CA", "EA:02", 1200, true) + "]}";
        radsec = radsec + "," + eap; // default's EAP too, on both servers
        return "{\"servers\":[{\"serverId\":1,\"self\":true,\"stale\":false,\"uses\":[" + radsec + "," + harbour
                + "]},{\"serverId\":2,\"self\":false,\"stale\":false,\"updatedAt\":\"2026-12-20T10:02:00Z\","
                + "\"uses\":[" + radsec + "," + harbourOld + "]}]}";
    }

    private static void certificates(HttpExchange exchange) throws IOException {
        if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        String[] parts = path.split("/");
        String name = parts.length > 2 ? parts[2] : null;
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (method.equals("GET") && name == null) {
            StringBuilder all = new StringBuilder();
            new TreeMap<>(CERTS).forEach((n, r) -> all.append(all.isEmpty() ? "" : ",").append(storedJson(n, r)));
            respond(exchange, 200, "{\"certificates\":[" + all + "]}");
        } else if (method.equals("GET") && name.equals("_loaded")) {
            respond(exchange, 200, loadedJson());
        } else if (method.equals("GET") && parts.length > 3 && parts[3].equals("pem") && CERTS.containsKey(name)) {
            byte[] pem = ("-----BEGIN CERTIFICATE-----\nMIIB" + name + "\n-----END CERTIFICATE-----\n")
                    .getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().add("Content-Type", "application/x-pem-file");
            exchange.sendResponseHeaders(200, pem.length);
            exchange.getResponseBody().write(pem);
            exchange.close();
        } else if (method.equals("POST") && "_check".equals(name)) {
            boolean wrongKey = body.contains("WRONG KEY");
            respond(exchange, 200, "{\"storable\":" + !wrongKey + ",\"refusals\":[" + (wrongKey
                    ? "{\"field\":\"key\",\"message\":\"is not the key of CN=lounge.airport.example\"}" : "")
                    + "],\"endsAtRoot\":false,\"warnings\":[\"valid for 400 days: Apple devices refuse a TLS server"
                    + " certificate valid for more than 398\"],\"certificates\":[" + cert("lounge.airport.example",
                            "Airport Issuing CA", "FF:01", 330, false) + "]}");
        } else if (method.equals("POST") && name == null) {
            CERT_WRITES.add("POST " + body);
            String n = body.replaceAll(".*\"name\":\"([^\"]*)\".*", "$1");
            if (body.contains("WRONG KEY")) {
                respond(exchange, 422, "[{\"field\":\"key\",\"message\":\"is not the key of CN=lounge.airport.example\"}]");
                return;
            }
            String kind = body.contains("\"kind\":\"ca\"") ? "ca" : "server";
            long v = VERSIONS.incrementAndGet();
            CERTS.put(n, new CertRow(kind, cert("lounge.airport.example", "Airport Issuing CA", "FF:01", 330,
                    kind.equals("ca")), "", v));
            exchange.getResponseHeaders().add("ETag", "\"" + v + "\"");
            respond(exchange, 201, "{\"name\":" + q(n) + ",\"version\":" + v + ",\"certificates\":["
                    + CERTS.get(n).certificate() + "]}");
        } else if (method.equals("PUT") && CERTS.containsKey(name)) {
            CERT_WRITES.add("PUT " + name + " " + exchange.getRequestHeaders().getFirst("If-Match") + " " + body);
            CertRow r = CERTS.get(name);
            if (!("\"" + r.version() + "\"").equals(exchange.getRequestHeaders().getFirst("If-Match"))
                    && !Long.toString(r.version()).equals(exchange.getRequestHeaders().getFirst("If-Match"))) {
                respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                return;
            }
            long v = VERSIONS.incrementAndGet();
            CERTS.put(name, new CertRow(r.kind(), cert("guest.harbour.example", "Harbour Issuing CA", "AB:CD:EF", 365,
                    false), r.usedBy(), v));
            respond(exchange, 200, "{\"name\":" + q(name) + ",\"version\":" + v + ",\"certificates\":["
                    + CERTS.get(name).certificate() + "]}");
        } else if (method.equals("DELETE") && CERTS.containsKey(name)) {
            CERT_WRITES.add("DELETE " + name);
            if (!CERTS.get(name).usedBy().isEmpty()) {
                respond(exchange, 409, "{\"error\":\"certificate " + name + " is in use: virtual-server.harbour.radsec.ca"
                        + " name it; change those first\"}");
                return;
            }
            CERTS.remove(name);
            respond(exchange, 204, "");
        } else {
            respond(exchange, 404, "{\"error\":\"no such certificate\"}");
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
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
