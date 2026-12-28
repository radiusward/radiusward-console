/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** A certificate of the configuration database. */
public record StoredCertificate(String name, String kind, long version, Instant changedAt, String changedBy,
        List<String> problems, List<String> warnings, boolean endsAtRoot, List<Cert> certificates, List<Use> usedBy,
        List<String> sameAs) {

    public StoredCertificate(String name, String kind, long version, Instant changedAt, String changedBy,
            List<String> problems, List<String> warnings, boolean endsAtRoot, List<Cert> certificates,
            List<Use> usedBy) {
        this(name, kind, version, changedAt, changedBy, problems, warnings, endsAtRoot, certificates, usedBy,
                List.of());
    }

    /** Its fingerprint: the certificate's, or a CA's first one; empty without. */
    String fingerprint() {
        return certificates.isEmpty() ? "" : certificates.getFirst().sha256();
    }

    StoredCertificate withSameAs(List<String> others) {
        return new StoredCertificate(name, kind, version, changedAt, changedBy, problems, warnings, endsAtRoot, certificates,
                usedBy, List.copyOf(others));
    }

    static StoredCertificate of(JsonObject o) {
        List<String> problems = new ArrayList<>();
        o.getJsonArray("problems", new JsonArray()).forEach(p -> problems.add(ServerWords.plain(String.valueOf(p))));
        List<String> warnings = new ArrayList<>();
        o.getJsonArray("warnings", new JsonArray()).forEach(p -> warnings.add(String.valueOf(p)));
        List<Use> used = new ArrayList<>();
        JsonArray u = o.getJsonArray("usedBy", new JsonArray());
        for (int i = 0; i < u.size(); i++) {
            used.add(new Use(u.getJsonObject(i).getString("virtualServer", ""),
                    u.getJsonObject(i).getString("setting", "")));
        }
        String changed = o.getString("changedAt");
        return new StoredCertificate(o.getString("name"), o.getString("kind", "server"), o.getLong("version", -1L),
                changed == null ? null : Instant.parse(changed), o.getString("changedBy", ""), List.copyOf(problems),
                List.copyOf(warnings), o.getBoolean("endsAtRoot", false), Cert.all(o.getJsonArray("certificates")),
                List.copyOf(used));
    }

    public boolean ca() {
        return "ca".equals(kind);
    }

    /** When it was stored or renewed: {@code 20 Dec 2026 16:08 UTC}. */
    public String changedText() {
        return changedAt == null ? "" : Times.dayTime(changedAt);
    }

    /** A setting that names a stored certificate: its virtual server and the key ({@code radsec.ca}). */
    public record Use(String virtualServer, String setting) {

        /** What the setting uses it for, in words. */
        public String text() {
            return CertificateWords.family(setting.substring(0, setting.lastIndexOf('.') + 1))
                    + (setting.endsWith(".ca") ? " (CA)" : "");
        }
    }
}
