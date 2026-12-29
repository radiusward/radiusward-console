/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One certificate as a RADIUS server read it. */
public record Cert(String subject, String issuer, List<String> names, String keyType, int keyBits, boolean ca,
        List<String> uses, String serial, String sha256, Instant notBefore, Instant notAfter) {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    /** The extended key uses in words; another one as its OID. */
    private static final Map<String, String> USES = Map.of(
            "1.3.6.1.5.5.7.3.1", "Server Authentication",
            "1.3.6.1.5.5.7.3.2", "Client Authentication",
            "2.5.29.37.0", "any use");

    /** The longest validity Apple devices accept for a TLS server certificate. */
    static final long APPLE_DAYS = 398;

    static Cert of(JsonObject o) {
        List<String> names = new ArrayList<>();
        o.getJsonArray("names", new JsonArray()).forEach(n -> names.add(String.valueOf(n)));
        List<String> uses = new ArrayList<>();
        o.getJsonArray("uses", new JsonArray()).forEach(n -> uses.add(String.valueOf(n)));
        return new Cert(o.getString("subject", ""), o.getString("issuer", ""), List.copyOf(names),
                o.getString("keyType", ""), o.getInteger("keyBits", 0), o.getBoolean("ca", false),
                List.copyOf(uses), o.getString("serial", ""), o.getString("sha256", ""),
                Instant.parse(o.getString("notBefore")), Instant.parse(o.getString("notAfter")));
    }

    static List<Cert> all(JsonArray list) {
        List<Cert> out = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                out.add(of(list.getJsonObject(i)));
            }
        }
        return List.copyOf(out);
    }

    /** Its common name, or the whole subject without one. */
    public String cn() {
        return commonName(subject);
    }

    public String issuerCn() {
        return commonName(issuer);
    }

    public boolean selfSigned() {
        return subject.equals(issuer);
    }

    /** Whole days until it expires; negative once it has. */
    public long daysLeft() {
        return Math.floorDiv(Duration.between(Instant.now(), notAfter).toHours(), 24);
    }

    /** How its expiry is shown: bad within 14 days or expired, warn within 30, ok after. */
    public String tone() {
        long d = daysLeft();
        return d <= 14 ? "bad" : d <= 30 ? "warn" : "ok";
    }

    public String validText() {
        long d = daysLeft();
        if (notAfter.isBefore(Instant.now())) {
            return "expired " + (d == -1 ? "yesterday" : -d + " days ago");
        }
        return d <= 30 ? (d == 0 ? "expires today" : d + (d == 1 ? " day left" : " days left")) : d + " days";
    }

    /** The day it expires, as {@code 23 Dec 2026}. */
    public String until() {
        return DATE.format(notAfter);
    }

    public String from() {
        return DATE.format(notBefore);
    }

    public long validityDays() {
        return Duration.between(notBefore, notAfter).toDays();
    }

    /** Valid for longer than Apple devices accept for a TLS server certificate. */
    public boolean overApple() {
        return validityDays() > APPLE_DAYS;
    }

    /** Its key in words: {@code ECDSA P-256}, {@code RSA 2048}. */
    public String keyText() {
        return switch (keyType) {
            case "EC" -> "ECDSA P-" + keyBits;
            case "RSA" -> "RSA " + keyBits;
            default -> keyType + (keyBits > 0 ? " " + keyBits : "");
        };
    }

    public boolean weakKey() {
        return "RSA".equals(keyType) && keyBits < 2048;
    }

    /** Its extended key uses in words; {@code any} when it lists none. */
    public String usesText() {
        if (uses.isEmpty()) {
            return "any (no extended key use)";
        }
        List<String> out = new ArrayList<>();
        uses.forEach(u -> out.add(USES.getOrDefault(u, u)));
        return String.join(", ", out);
    }

    public boolean serverAuth() {
        return uses.isEmpty() || uses.contains("1.3.6.1.5.5.7.3.1") || uses.contains("2.5.29.37.0");
    }

    public boolean dnsName() {
        return names.stream().anyMatch(n -> n.startsWith("DNS:"));
    }

    public String namesText() {
        return names.isEmpty() ? "" : String.join(", ", names);
    }

    /** The first and last groups of its fingerprint, for a narrow cell: {@code 9B:2E:61:…:C4:07}. */
    public String shortSha256() {
        return sha256.length() > 24 ? sha256.substring(0, 8) + ":…:" + sha256.substring(sha256.length() - 5)
                : sha256;
    }

    static String commonName(String subject) {
        for (String part : subject.split(",(?=(?:[^\"]*+\"[^\"]*+\")*+[^\"]*+$)")) {
            String p = part.trim();
            if (p.regionMatches(true, 0, "CN=", 0, 3)) {
                return p.substring(3);
            }
        }
        return subject;
    }

    static String shortSha(String sha) {
        return sha.length() > 24 ? sha.substring(0, 8) + ":…" : sha;
    }
}
