/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.annotation.ClientHeaderParam;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * The RADIUS servers' proxies and IP pools (S13, {@code /proxy}, {@code /pools}), with {@code config.api.token}, on the
 * same client settings as {@link ConfigApi}: read-only, answers as they are.
 */
@RegisterRestClient(configKey = "radiusward-config")
@ClientHeaderParam(name = "Authorization", value = "Bearer ${radiusward.config.token}")
@Produces(MediaType.APPLICATION_JSON)
public interface NetworkApi {

    /** Every server's proxies: realms, pools of home servers, home servers with their status checks, DNS lookups. */
    @GET
    @Path("/proxy")
    Response proxy();

    /** Every pool of every virtual server's authentication, with its use. */
    @GET
    @Path("/pools")
    Response pools();

    /** A pool's leases in use, those of {@code q} (address, user, device). */
    @GET
    @Path("/pools/{name}/leases")
    Response leases(@PathParam("name") String name, @QueryParam("q") String q,
            @QueryParam("virtual-server") String virtualServer);

    /** A home server out of its pools for maintenance, or back (ADR 0079). */
    @jakarta.ws.rs.POST
    @Path("/proxy/homes/{name}/{action}")
    Response home(@PathParam("name") String name, @PathParam("action") String action);

    /** Frees a held lease (ADR 0079). */
    @jakarta.ws.rs.POST
    @Path("/pools/{name}/leases/{address}/release")
    Response release(@PathParam("name") String name, @PathParam("address") String address,
            @QueryParam("virtual-server") String virtualServer);
}
