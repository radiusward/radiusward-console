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
 * The RADIUS servers' write API for virtual servers (ADR 0074, V6c), with {@code config.api.token}. Every answer comes
 * back as it is, refusals included ({@code disable-default-mapper}): a 422 names the setting it refuses, a 412 says
 * someone changed it meanwhile, and the page shows each where it belongs.
 */
@RegisterRestClient(configKey = "radiusward-config")
@Path("/virtual-servers")
@Produces(MediaType.APPLICATION_JSON)
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
public interface ConfigApi {

    /** {@code {"name": …, "settings": {…}}}: 201 with its version and, for a catch-all, its secret once. */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    Response create(String json);

    /** {@code {"settings": {…}}}, all of them: 200 with the new version, 412 when {@code version} is not the current one. */
    @PUT
    @Path("{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    Response replace(@PathParam("name") String name, @HeaderParam("If-Match") String version, String json);

    @DELETE
    @Path("{name}")
    Response delete(@PathParam("name") String name, @HeaderParam("If-Match") String version);

    /** What deleting it stops: its NAS entries, ports and requests. */
    @GET
    @Path("{name}/impact")
    Response impact(@PathParam("name") String name);

    /** Closes a port it moved away from (draining), with the connections it accepted. */
    @POST
    @Path("{name}/ports/{port}/close")
    Response closePort(@PathParam("name") String name, @PathParam("port") int port);


    /** {@code {"overlap": "24h"}}: a new catch-all secret, answered once; the old one accepted until {@code previousUntil}. */
    @POST
    @Path("{name}/secret/rotate")
    @Consumes(MediaType.APPLICATION_JSON)
    Response rotate(@PathParam("name") String name, String json);

    /** {@code {"overlap": "24h"}}: a new API token of a stored virtual server, answered once (ADR 0074, V4c amended). */
    @POST
    @Path("{name}/api-token/rotate")
    @Consumes(MediaType.APPLICATION_JSON)
    Response rotateToken(@PathParam("name") String name, String json);

    /** Only its new API token from now on. */
    @POST
    @Path("{name}/api-token/end-overlap")
    Response endTokenOverlap(@PathParam("name") String name);

    /**
     * {@code {"store": …, "settings": {…}, "secrets": {"password": …}}}: whether that identity store opens and answers
     * with the settings as typed, before they are saved; nothing is stored (V6f).
     */
    @POST
    @Path("{name}/store-check")
    @Consumes(MediaType.APPLICATION_JSON)
    Response storeCheck(@PathParam("name") String name, String json);

    /** {@code {"user": …, "password": …, "nas": …, "attributes": {…}}}: how it would decide that login (V5g). */
    @POST
    @Path("{name}/login-test")
    @Consumes(MediaType.APPLICATION_JSON)
    Response loginTest(@PathParam("name") String name, String json);

    /** Only the new secret from now on. */
    @POST
    @Path("{name}/secret/end-overlap")
    Response endOverlap(@PathParam("name") String name);
}
