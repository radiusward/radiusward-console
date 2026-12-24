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
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * The RADIUS servers' NAS entries (ADR 0075, {@code /nas-clients}), with {@code config.api.token}, on the same client
 * settings as {@link ConfigApi}: answers come back as they are, refusals included.
 */
@RegisterRestClient(configKey = "radiusward-config")
@Path("/nas-clients")
@Produces(MediaType.APPLICATION_JSON)
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
public interface NasApi {

    /** One virtual server's entries: the file's, the database's and its catch-all; never a secret. */
    @GET
    Response list(@QueryParam("virtual-server") String virtualServer);

    @GET
    @Path("{name}")
    Response get(@PathParam("name") String name);

    /** {@code {"name", "settings", "secrets", "generate"}}: 201 with its version and the secrets made, once. */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    Response create(String json);

    @PUT
    @Path("{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response replace(@PathParam("name") String name, @HeaderParam("If-Match") String version, String json);

    @DELETE
    @Path("{name}")
    Response delete(@PathParam("name") String name, @HeaderParam("If-Match") String version);

    /** The devices behind an entry that tells them apart by MAC (ADR 0077): seen, registered, blocked. */
    @GET
    @Path("{name}/devices")
    Response devices(@PathParam("name") String name, @QueryParam("q") String q, @QueryParam("state") String state);

    /** {@code {"name", "state"}}: registers or blocks one device. */
    @PUT
    @Path("{name}/devices/{mac}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response device(@PathParam("name") String name, @PathParam("mac") String mac, String json);

    /** {@code {"devices": {mac: {"name", "state"}}}}: several at once, in one transaction. */
    @POST
    @Path("{name}/devices")
    @Consumes(MediaType.APPLICATION_JSON)
    Response importDevices(@PathParam("name") String name, String json);

    @DELETE
    @Path("{name}/devices/{mac}")
    Response forget(@PathParam("name") String name, @PathParam("mac") String mac);
}
