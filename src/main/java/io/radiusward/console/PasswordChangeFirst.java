/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.security.ForbiddenException;
import io.quarkus.security.identity.SecurityIdentity;
import io.radiusward.console.session.SessionStore;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

/**
 * A login that is not finished (a temporary password to replace, a one-time code to set up or to enter) has only that
 * stage's role, so every other page refuses it; this sends it to its stage's page instead of showing "forbidden"
 * (htmx requests get {@code HX-Redirect}). Other refusals stay 403.
 */
public class PasswordChangeFirst {

    @Inject
    SecurityIdentity identity;

    @ServerExceptionMapper
    public Response forbidden(ForbiddenException e, HttpHeaders headers) {
        String stagePage = StagePages.forRole(identity.getRoles());
        if (stagePage == null) {
            return Response.status(Response.Status.FORBIDDEN).build();
        }
        if (headers.getHeaderString("HX-Request") != null) {
            return Response.ok().header("HX-Redirect", stagePage).build();
        }
        return Response.seeOther(URI.create(stagePage)).build();
    }
}
