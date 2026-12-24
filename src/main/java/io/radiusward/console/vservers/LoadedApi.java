/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * What every RADIUS server has loaded ({@code GET /loaded}, ADR 0080): its TACACS+ rules file and NAS entries, and
 * whether they are the same on every server; with {@code config.api.token}, read-only.
 */
@RegisterRestClient(configKey = "radiusward-config")
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
@Produces(MediaType.APPLICATION_JSON)
public interface LoadedApi {

    @GET
    @Path("/loaded")
    Response loaded();

    /** The sinks as the cluster keeps them: required, detached, how far behind, their lease. */
    @GET
    @Path("/sinks")
    Response sinks();

    /** The TACACS+ rules a server runs, as written (ADR 0081). */
    @GET
    @Path("/tacacs/rules")
    Response tacacsRules();

    /** The rules file's text as it runs (ADR 0081). */
    @GET
    @Path("/tacacs/rules/file")
    @Produces(MediaType.TEXT_PLAIN)
    Response tacacsRulesFile();

    /** Which rule decides a request, as the server would (ADR 0081); a JSON object as body. */
    @jakarta.ws.rs.POST
    @Path("/tacacs/check")
    @jakarta.ws.rs.Consumes(MediaType.APPLICATION_JSON)
    Response tacacsCheck(String body);
}
