/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.radiusward.console.WebAddress;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The provider's discovery document ({@code <issuer>/.well-known/openid-configuration}): its logout address, and
 * whether it answers at all. Kept for ten minutes per issuer, so logging out does not ask the provider every time.
 */
@ApplicationScoped
public class SsoDiscovery {

    private static final Duration KEEP = Duration.ofMinutes(10);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private record Known(JsonObject document, Instant until) {}

    private final ConcurrentHashMap<String, Known> known = new ConcurrentHashMap<>();

    /** The provider's document, fetched now (for a check) or from the last ten minutes. */
    public JsonObject document(String issuer, boolean fresh) throws Exception {
        Known k = known.get(issuer);
        if (!fresh && k != null && k.until().isAfter(Instant.now())) {
            return k.document();
        }
        String url = WebAddress.withoutEndSlashes(issuer) + "/.well-known/openid-configuration";
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IllegalStateException("the provider answered " + r.statusCode());
        }
        JsonObject doc = new JsonObject(r.body());
        known.put(issuer, new Known(doc, Instant.now().plus(KEEP)));
        return doc;
    }

    /** The provider's logout address (RP-initiated logout), if it has one and answers. */
    public Optional<String> endSession(String issuer) {
        try {
            String end = document(issuer, false).getString("end_session_endpoint");
            return end == null || end.isBlank() ? Optional.empty() : Optional.of(end);
        } catch (Exception e) {
            return Optional.empty(); // the console logs out anyway
        }
    }
}
