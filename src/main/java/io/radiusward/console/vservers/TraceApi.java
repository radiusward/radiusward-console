/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/** The RADIUS servers' trace conditions (ADR 0052, amended), with {@code trace.api.token}. */
@RegisterRestClient(configKey = "radiusward-config")
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.trace.token}")
@Produces(MediaType.APPLICATION_JSON)
public interface TraceApi {

    /** The running conditions, each with its id, who asked and why, and until when. */
    @GET
    @Path("/trace")
    Response conditions();

    /**
     * The next logins of a user, through a NAS client or of a device (one of them, the others {@code null}), for
     * {@code duration} ({@code 15m}, {@code 1h}, {@code 24h}).
     */
    @POST
    @Path("/trace")
    Response start(@QueryParam("user") String user, @QueryParam("nas") String nas, @QueryParam("station") String station,
            @QueryParam("for") String duration, @QueryParam("by") String by, @QueryParam("reason") String reason);

    /** Stops one condition. */
    @DELETE
    @Path("/trace/{id}")
    Response stop(@PathParam("id") String id);
}
