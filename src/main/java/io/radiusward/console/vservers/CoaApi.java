/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * The RADIUS servers' CoA API (ADR 0036, {@code /coa}), with {@code coa.api.token} ({@code RADIUSWARD_COA_API_TOKEN}):
 * it ends users' sessions on their NAS, so the console holds it only when the operator gives it.
 */
@RegisterRestClient(configKey = "radiusward-config")
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.api.token}")
@Produces(MediaType.APPLICATION_JSON)
public interface CoaApi {

    /** A Disconnect-Request to every active session of {@code user} of {@code virtualServer}. */
    @POST
    @Path("/coa/disconnect")
    Response disconnect(@QueryParam("user") String user, @QueryParam("virtual-server") String virtualServer);

    /** A Disconnect-Request to one session: its Acct-Session-Id on NAS entry {@code nas}. */
    @POST
    @Path("/coa/disconnect")
    Response disconnectSession(@QueryParam("nas") String nas, @QueryParam("session") String session);

    /**
     * A Disconnect-Request to one session by its key, the sink's {@code session_key}: also behind an entry that tells
     * its devices apart (radiusward with ADR 0036 amended).
     */
    @POST
    @Path("/coa/disconnect")
    Response disconnectKey(@QueryParam("session-key") String sessionKey);

    /**
     * Closes one session in the cluster by its key, without asking its NAS: the NAS no longer has it (ADR 0082). 200
     * closed, 404 not open, 409 the cluster does not run it yet. Older servers take any other path for a Disconnect.
     */
    @POST
    @Path("/coa/close")
    Response closeKey(@QueryParam("session-key") String sessionKey);

    /** A CoA-Request with {@code attributes} (users-file lines) to one session by its key. */
    @POST
    @Path("/coa/update")
    @jakarta.ws.rs.Consumes(MediaType.TEXT_PLAIN)
    Response updateKey(@QueryParam("session-key") String sessionKey, String attributes);

    /** A CoA-Request with {@code attributes} to every active session of {@code user} of {@code virtualServer}. */
    @POST
    @Path("/coa/update")
    @jakarta.ws.rs.Consumes(MediaType.TEXT_PLAIN)
    Response updateUser(@QueryParam("user") String user, @QueryParam("virtual-server") String virtualServer,
            String attributes);
}
