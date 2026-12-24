/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.radiusward.console.common.ConsoleModules;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/** Answers 404 for the pages of a module that is switched off, before routing or login, as if it were not built in. */
public class ModuleGate {

    @Inject
    ConsoleModules modules;

    @ServerRequestFilter(preMatching = true)
    public Response gate(ContainerRequestContext request) {
        String path = request.getUriInfo().getPath();
        return modules.isDisabledPath(path) ? Response.status(Response.Status.NOT_FOUND).build() : null;
    }
}
