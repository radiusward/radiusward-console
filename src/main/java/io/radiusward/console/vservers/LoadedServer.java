/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.util.List;

/** One RADIUS server's report: the certificates and CAs it loaded. */
public record LoadedServer(int id, boolean self, boolean stale, Instant updatedAt, List<Context> contexts) {

    public String name() {
        return "server " + id;
    }

    /** One TLS context of one RADIUS server: what it loaded. */
    public record Context(int serverId, String use, String family, String virtualServer, String certificate, String key,
            String ca, String revocation, boolean softFail, String ocspUrl, Instant crlNextUpdate, Instant loadedAt,
            long reloads, long reloadFailures, String lastError, Instant lastErrorAt, List<Cert> chain,
            List<Cert> trusted) {

        static Context of(int serverId, JsonObject o) {
            return new Context(serverId, o.getString("use", ""), o.getString("family", ""),
                    o.getString("virtualServer", "default"), o.getString("certificate", ""), o.getString("key", ""),
                    o.getString("ca"),
                    o.getString("revocation", "none"), o.getBoolean("softFail", false), o.getString("ocspUrl"),
                    instant(o.getString("crlNextUpdate")), instant(o.getString("loadedAt")), o.getLong("reloads", 0L),
                    o.getLong("reloadFailures", 0L), o.getString("lastError"), instant(o.getString("lastErrorAt")),
                    Cert.all(o.getJsonArray("chain")), Cert.all(o.getJsonArray("trusted")));
        }

        /** The SHA-256 of the certificate it presents; empty before one loaded. */
        String presented() {
            return chain.isEmpty() ? "" : chain.getFirst().sha256();
        }
    }

    /** This server's context among {@code contexts}, the first otherwise. */
    static Context first(List<Context> contexts, List<LoadedServer> servers) {
        for (LoadedServer s : servers) {
            if (s.self()) {
                for (Context c : contexts) {
                    if (c.serverId() == s.id()) {
                        return c;
                    }
                }
            }
        }
        return contexts.getFirst();
    }

    static Instant instant(String text) {
        return text == null || text.isEmpty() ? null : Instant.parse(text);
    }
}
