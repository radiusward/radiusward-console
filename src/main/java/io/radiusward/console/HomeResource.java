/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.common.Roles;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** The overview every operator lands on after logging in. */
@Path("/")
@RolesAllowed(Roles.VIEWER)
public class HomeResource {

    @Inject
    @Location("home")
    Template home;

    @Inject
    SecurityIdentity identity;

    @Inject
    io.radiusward.console.session.SessionConfig sessionConfig;

    /**
     * The overview; right after signing in, the page asked for before it instead (once: its cookie is cleared), if it
     * is one of the console's own ({@link io.radiusward.console.session.ReturnTo}).
     */
    @GET
    @Produces(MediaType.TEXT_HTML)
    public jakarta.ws.rs.core.Response home(
            @jakarta.ws.rs.CookieParam(io.radiusward.console.session.ReturnTo.COOKIE) String returnTo) {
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
            return jakarta.ws.rs.core.Response.ok(home.data("operator", identity.getPrincipal().getName()))
                    .cookie(cleared)
                    .build();
        }
        return jakarta.ws.rs.core.Response.ok(home.data("operator", identity.getPrincipal().getName())).build();
    }
}
