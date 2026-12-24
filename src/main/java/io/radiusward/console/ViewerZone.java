/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.operator.ConsoleUsers;
import io.vertx.core.http.Cookie;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The time zone the person looking at a page sees times in. Times are stored as absolute (UTC) moments; only showing
 * them depends on the viewer: their choice in My account, else their browser's zone (app.js puts it in the
 * {@code tz} cookie), else {@code console.time-zone} (default UTC) — never the zone of the machine the console runs on.
 */
@RequestScoped
public class ViewerZone {

    public static final String COOKIE = "tz";

    /** Where the zone came from. */
    public enum Source {
        CHOSEN,
        BROWSER,
        DEFAULT
    }

    @Inject
    SecurityIdentity identity;

    @Inject
    ConsoleUsers users;

    @Inject
    RoutingContext request;

    @ConfigProperty(name = "console.time-zone", defaultValue = "UTC")
    String defaultZone;

    private ZoneId zone;
    private Source source;

    public ZoneId zone() {
        resolve();
        return zone;
    }

    public Source source() {
        resolve();
        return source;
    }

    /** The browser's zone from its cookie, if it sent a valid one. */
    public Optional<ZoneId> browser() {
        Cookie c = request.request().getCookie(COOKIE);
        if (c == null) {
            return Optional.empty();
        }
        try {
            // app.js writes the value URL-encoded (Asia%2FTokyo), as cookie values should be
            return parse(java.net.URLDecoder.decode(c.getValue(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** "Europe/Berlin, +01:00" at {@code at}. */
    public String label(Instant at) {
        return zone().getId() + ", " + at.atZone(zone()).format(DateTimeFormatter.ofPattern("xxx", Locale.ENGLISH));
    }

    private void resolve() {
        if (zone != null) {
            return;
        }
        if (!identity.isAnonymous()) {
            Optional<ZoneId> chosen = users.timeZone(identity.getPrincipal().getName()).flatMap(ViewerZone::parse);
            if (chosen.isPresent()) {
                zone = chosen.get();
                source = Source.CHOSEN;
                return;
            }
        }
        Optional<ZoneId> fromBrowser = browser();
        if (fromBrowser.isPresent()) {
            zone = fromBrowser.get();
            source = Source.BROWSER;
            return;
        }
        zone = parse(defaultZone).orElse(ZoneId.of("UTC"));
        source = Source.DEFAULT;
    }

    /** A region zone such as Europe/Berlin or UTC; {@code null} or anything else is not a zone. */
    public static Optional<ZoneId> parse(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            return Optional.empty();
        }
        try {
            return Optional.of(ZoneId.of(id.strip()));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
