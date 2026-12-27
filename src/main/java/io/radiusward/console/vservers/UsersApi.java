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

/** The RADIUS servers' {@code /users} (ADR 0083): the users of their writable SQL stores. */
@RegisterRestClient(configKey = "radiusward-config")
@Path("/users")
@Produces(MediaType.APPLICATION_JSON)
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
public interface UsersApi {

    @GET
    @Path("stores")
    Response stores();

    @GET
    @Path("stores/{store}/groups")
    Response groups(@PathParam("store") String store);

    @GET
    @Path("directory/{store}")
    Response directory(@PathParam("store") String store, @QueryParam("q") String q, @QueryParam("limit") int limit);

    @GET
    @Path("directory/{store}/{name}")
    Response directoryOne(@PathParam("store") String store, @PathParam("name") String name);

    @GET
    @Path("groups/{store}")
    Response groupList(@PathParam("store") String store);

    @GET
    @Path("groups/{store}/{name}")
    Response group(@PathParam("store") String store, @PathParam("name") String name);

    @POST
    @Path("groups/{store}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response createGroup(@PathParam("store") String store, String json);

    @PUT
    @Path("groups/{store}/{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response replaceGroup(@PathParam("store") String store, @PathParam("name") String name,
            @HeaderParam("If-Match") String version, String json);

    @DELETE
    @Path("groups/{store}/{name}")
    Response deleteGroup(@PathParam("store") String store, @PathParam("name") String name,
            @HeaderParam("If-Match") String version);

    @GET
    @Path("{store}")
    Response list(@PathParam("store") String store, @QueryParam("q") String q, @QueryParam("group") String group,
            @QueryParam("kind") String kind, @QueryParam("limit") int limit, @QueryParam("after") String after,
            @QueryParam("total") String total);

    @GET
    @Path("{store}/{name}")
    Response get(@PathParam("store") String store, @PathParam("name") String name);

    @POST
    @Path("{store}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response create(@PathParam("store") String store, String json);

    @PUT
    @Path("{store}/{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response replace(@PathParam("store") String store, @PathParam("name") String name,
            @HeaderParam("If-Match") String version, String json);

    @DELETE
    @Path("{store}/{name}")
    Response delete(@PathParam("store") String store, @PathParam("name") String name,
            @HeaderParam("If-Match") String version);
}
