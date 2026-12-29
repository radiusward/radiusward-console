/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.auditlog.RecentChanges;
import io.radiusward.console.common.Roles;
import io.radiusward.console.vservers.Overview;
import io.radiusward.console.vservers.Traces;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

/** The overview every operator lands on after logging in. */
@Path("/")
@RolesAllowed(Roles.VIEWER)
public class HomeResource {

    @Inject
    @Location("home")
    Template home;

    @Inject
    @Location("overview")
    Template part;

    @Inject
    SecurityIdentity identity;

    @Inject
    Overview overview;

    @Inject
    Traces traces;

    @Inject
    AuditLog audit;

    @Inject
    ViewerZone zone;

    @Inject
    io.radiusward.console.session.SessionConfig sessionConfig;

    /**
     * The overview; right after signing in, the page asked for before it instead (once: its cookie is cleared), if it
     * is one of the console's own ({@link io.radiusward.console.session.ReturnTo}).
     */
    @GET
    @Produces(MediaType.TEXT_HTML)
    public jakarta.ws.rs.core.Response home(
            @jakarta.ws.rs.CookieParam(io.radiusward.console.session.ReturnTo.COOKIE) String returnTo,
            @QueryParam("window") String window, @QueryParam("paused") boolean paused) {
        if (returnTo != null) {
            String page = java.net.URLDecoder.decode(returnTo, java.nio.charset.StandardCharsets.UTF_8);
            jakarta.ws.rs.core.NewCookie cleared = new jakarta.ws.rs.core.NewCookie.Builder(
                            io.radiusward.console.session.ReturnTo.COOKIE)
                    .value("")
                    .path("/")
                    .httpOnly(true)
                    .secure(sessionConfig.secureCookie())
                    .sameSite(jakarta.ws.rs.core.NewCookie.SameSite.LAX)
                    .maxAge(0)
                    .build();
            if (io.radiusward.console.session.ReturnTo.page(page)) {
                return jakarta.ws.rs.core.Response.seeOther(java.net.URI.create(page)).cookie(cleared).build();
            }
            return jakarta.ws.rs.core.Response.ok(filled(home, window, paused))
                    .cookie(cleared)
                    .build();
        }
        return jakarta.ws.rs.core.Response.ok(filled(home, window, paused)).build();
    }

    /** The page's content alone, refreshed by the page every ten seconds. */
    @GET
    @Path("overview")
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance part(@QueryParam("window") String window) {
        return filled(part, window, false);
    }

    /** What somebody changed, for the last card. */
    public record Deed(String at, String who, String sentence, String link) {}

    private TemplateInstance filled(Template template, String window, boolean paused) {
        String name = identity.getPrincipal().getName();
        boolean admin = identity.hasRole(Roles.ADMIN); // the audit log is theirs; the others see what they changed
        String chosen = "today".equals(window) || "7d".equals(window) ? window : "hour";
        Overview.Reading reading = overview.read();
        Overview.Logins logins = overview.logins(chosen, zone.zone());
        List<String[]> bars = Overview.bars(logins, chosen);
        return template.data("operator", name)
                .data("admin", admin)
                .data("o", reading)
                .data("window", chosen)
                .data("windowText", "7d".equals(chosen) ? "7 days" : "today".equals(chosen) ? "today" : "last hour")
                .data("before", Overview.before(chosen))
                .data("paused", paused)
                .data("logins", logins)
                .data("bars", bars)
                .data("barsWidth", bars.size() * 10)
                .data("servers", Overview.servers(reading, logins.shown()))
                .data("traces", traces.available() ? traces.running() : null)
                .data("deeds", RecentChanges.read(audit, admin ? null : name, 5).stream()
                        .map(c -> new Deed(Overview.when(c.at()), c.who(), c.sentence(),
                                admin ? c.link(zone.zone()) : null)).toList());
    }
}
