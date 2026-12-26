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

/** {@code /certificates}: those stored in the database, those the servers loaded, and their writes. */
final class FakeCertificates {

    private FakeCertificates() {}

    /** A stored certificate (ADR 0076): its kind, its certificate's JSON, the settings naming it, its version. */
    record CertRow(String kind, String certificate, String usedBy, long version) {}

    /** The stored certificates, by name; tests add and remove. */
    static final Map<String, CertRow> CERTS = new ConcurrentHashMap<>();

    /** Every certificate write: method, name, body (a key included: the test checks it is sent once). */
    static final List<String> CERT_WRITES = new CopyOnWriteArrayList<>();

    /** One certificate as the servers report it, valid until {@code days} from now. */
    static String cert(String cn, String issuer, String sha, long days, boolean ca) {
        java.time.Instant now = java.time.Instant.now();
        return "{\"subject\":" + FakeServerApi.q("CN=" + cn) + ",\"issuer\":" + FakeServerApi.q("CN=" + issuer) + ",\"keyType\":\"EC\",\"keyBits\":256,"
                + "\"ca\":" + ca + ",\"serial\":\"4F:1A:9C\",\"sha256\":" + FakeServerApi.q(sha) + ",\"notBefore\":"
                + FakeServerApi.q(now.minus(java.time.Duration.ofDays(365 - days)).toString()) + ",\"notAfter\":"
                + FakeServerApi.q(now.plus(java.time.Duration.ofDays(days)).plusSeconds(3600).toString()) + ",\"names\":["
                + (ca ? "" : FakeServerApi.q("DNS:" + cn)) + "],\"uses\":[" + (ca ? "" : "\"1.3.6.1.5.5.7.3.1\"") + "]}";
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

    static String storedJson(String name, CertRow r) {
        return "{\"name\":" + FakeServerApi.q(name) + ",\"kind\":" + FakeServerApi.q(r.kind()) + ",\"version\":" + r.version()
                + ",\"changedAt\":\"2026-12-20T10:00:00Z\",\"changedBy\":\"config.api.token\",\"problems\":[],"
                + "\"usedBy\":[" + r.usedBy() + "],\"endsAtRoot\":" + "ca".equals(r.kind()) + ",\"warnings\":[],"
                + "\"certificates\":[" + r.certificate() + "]}";
    }

    static String loadedJson() {
        String radsec = "{\"use\":\"radsec\",\"family\":\"radsec\",\"virtualServer\":\"default\","
                + "\"certificate\":\"/etc/radiusward/tls/radsec.pem\",\"key\":\"/etc/radiusward/tls/radsec.key\","
                + "\"ca\":\"/etc/radiusward/tls/devices.pem\","
                + "\"revocation\":\"none\",\"softFail\":false,\"reloads\":0,\"reloadFailures\":0,\"chain\":["
                + cert("radius.example.org", "Example Issuing CA 2", RADSEC_SHA, 9, false) + "],\"trusted\":["
                + cert("Corp Device CA", "Example Root CA", "EE:01", 1600, true) + "]}";
        String harbour = "{\"use\":\"radsec:harbour\",\"family\":\"radsec\",\"virtualServer\":\"harbour\","
                + "\"certificate\":\"db:guest.harbour\",\"ca\":\"db:harbour-devices\",\"revocation\":\"crl\","
                + "\"softFail\":false,\"crlNextUpdate\":" + FakeServerApi.q(java.time.Instant.now().plusSeconds(18 * 3600).toString())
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

    static void certificates(HttpExchange exchange) throws IOException {
        if (!("Bearer " + FakeServerApi.TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            FakeServerApi.respond(exchange, 401, "{\"error\":\"missing or wrong bearer token\"}");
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
            FakeServerApi.respond(exchange, 200, "{\"certificates\":[" + all + "]}");
        } else if (method.equals("GET") && name.equals("_loaded")) {
            FakeServerApi.respond(exchange, 200, loadedJson());
        } else if (method.equals("GET") && parts.length > 3 && parts[3].equals("pem") && CERTS.containsKey(name)) {
            byte[] pem = ("-----BEGIN CERTIFICATE-----\nMIIB" + name + "\n-----END CERTIFICATE-----\n")
                    .getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().add("Content-Type", "application/x-pem-file");
            exchange.sendResponseHeaders(200, pem.length);
            exchange.getResponseBody().write(pem);
            exchange.close();
        } else if (method.equals("POST") && "_check".equals(name)) {
            boolean wrongKey = body.contains("WRONG KEY");
            FakeServerApi.respond(exchange, 200, "{\"storable\":" + !wrongKey + ",\"refusals\":[" + (wrongKey
                    ? "{\"field\":\"key\",\"message\":\"is not the key of CN=lounge.airport.example\"}" : "")
                    + "],\"endsAtRoot\":false,\"warnings\":[\"valid for 400 days: Apple devices refuse a TLS server"
                    + " certificate valid for more than 398\"],\"certificates\":[" + cert("lounge.airport.example",
                            "Airport Issuing CA", "FF:01", 330, false) + "]}");
        } else if (method.equals("POST") && name == null) {
            CERT_WRITES.add("POST " + body);
            String n = body.replaceAll(".*\"name\":\"([^\"]*)\".*", "$1");
            if (body.contains("WRONG KEY")) {
                FakeServerApi.respond(exchange, 422, "[{\"field\":\"key\",\"message\":\"is not the key of CN=lounge.airport.example\"}]");
                return;
            }
            String kind = body.contains("\"kind\":\"ca\"") ? "ca" : "server";
            long v = FakeServerApi.VERSIONS.incrementAndGet();
            CERTS.put(n, new CertRow(kind, cert("lounge.airport.example", "Airport Issuing CA", "FF:01", 330,
                    kind.equals("ca")), "", v));
            exchange.getResponseHeaders().add("ETag", "\"" + v + "\"");
            FakeServerApi.respond(exchange, 201, "{\"name\":" + FakeServerApi.q(n) + ",\"version\":" + v + ",\"certificates\":["
                    + CERTS.get(n).certificate() + "]}");
        } else if (method.equals("PUT") && CERTS.containsKey(name)) {
            CERT_WRITES.add("PUT " + name + " " + exchange.getRequestHeaders().getFirst("If-Match") + " " + body);
            CertRow r = CERTS.get(name);
            if (!("\"" + r.version() + "\"").equals(exchange.getRequestHeaders().getFirst("If-Match"))
                    && !Long.toString(r.version()).equals(exchange.getRequestHeaders().getFirst("If-Match"))) {
                FakeServerApi.respond(exchange, 412, "{\"error\":\"changed meanwhile\"}");
                return;
            }
            long v = FakeServerApi.VERSIONS.incrementAndGet();
            CERTS.put(name, new CertRow(r.kind(), cert("guest.harbour.example", "Harbour Issuing CA", "AB:CD:EF", 365,
                    false), r.usedBy(), v));
            FakeServerApi.respond(exchange, 200, "{\"name\":" + FakeServerApi.q(name) + ",\"version\":" + v + ",\"certificates\":["
                    + CERTS.get(name).certificate() + "]}");
        } else if (method.equals("DELETE") && CERTS.containsKey(name)) {
            CERT_WRITES.add("DELETE " + name);
            if (!CERTS.get(name).usedBy().isEmpty()) {
                FakeServerApi.respond(exchange, 409, "{\"error\":\"certificate " + name + " is in use: virtual-server.harbour.radsec.ca"
                        + " name it; change those first\"}");
                return;
            }
            CERTS.remove(name);
            FakeServerApi.respond(exchange, 204, "");
        } else {
            FakeServerApi.respond(exchange, 404, "{\"error\":\"no such certificate\"}");
        }
    }
}
