/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * The RADIUS servers' certificates (ADR 0076, {@code /certificates}), with {@code config.api.token}, on the same client
 * settings as {@link ConfigApi}: answers come back as they are, refusals included. A key goes out in a write and never
 * comes back.
 */
@RegisterRestClient(configKey = "radiusward-config")
@Path("/certificates")
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
public interface CertificatesApi {

    /** The stored certificates, each with what is in it and the settings that name it. */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    Response list();

    /** What every RADIUS server loaded for each TLS context it serves. */
    @GET
    @Path("_loaded")
    @Produces(MediaType.APPLICATION_JSON)
    Response loaded();

    /** A stored certificate's certificates as PEM: public, for a device profile. */
    @GET
    @Path("{name}/pem")
    Response pem(@PathParam("name") String name);

    /** {@code {"kind", "pem", "key"}}: what was read and whether it may be stored; nothing is stored. */
    @POST
    @Path("_check")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    Response check(String json);

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    Response create(String json);

    @PUT
    @Path("{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    Response replace(@PathParam("name") String name, @HeaderParam("If-Match") String version, String json);

    @DELETE
    @Path("{name}")
    Response delete(@PathParam("name") String name, @HeaderParam("If-Match") String version);
}
