// Copyright 2026 The radiusward Authors
// SPDX-License-Identifier: Apache-2.0

package io.radiusward.console.operators;

import jakarta.annotation.security.PermitAll;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;

/**
 * The Team page was called Operators at /operators: bookmarks and links there land on /team (same query). Only a
 * redirect; /team itself checks who may see it.
 */
@Path("/operators")
@PermitAll
public class OldTeamLinks {

    @GET
    public Response page(@Context UriInfo uri) {
        return moved(uri, "");
    }

    @GET
    @Path("{rest: .+}")
    public Response below(@Context UriInfo uri) {
        return moved(uri, "/" + uri.getPathParameters().getFirst("rest"));
    }

    private static Response moved(UriInfo uri, String rest) {
        String query = uri.getRequestUri().getRawQuery();
        return Response.status(Response.Status.MOVED_PERMANENTLY)
                .location(URI.create("/team" + rest + (query == null ? "" : "?" + query)))
                .build();
    }
}
