/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.util.List;

/**
 * The sign-in pages (log in, forgot, setup, new password, one-time code, reset links, sign-on) have their own layout
 * and stylesheet. Reached from the console's pages, where htmx swaps only the body (logging out, a session that ran
 * out, a link), they would keep the console's stylesheet and look broken. Asked for by htmx, they answer with
 * {@code HX-Redirect} instead: the browser loads them in full.
 */
@Provider
@PreMatching
public class FullPageForSignIn implements ContainerRequestFilter {

    static final List<String> SIGN_IN_PAGES = List.of("/login", "/setup", "/reset/");

    @Override
    public void filter(ContainerRequestContext request) {
        if (request.getHeaderString("HX-Request") == null || !"GET".equals(request.getMethod())) {
            return;
        }
        String path = request.getUriInfo().getRequestUri().getRawPath();
        if (SIGN_IN_PAGES.stream().anyMatch(p -> path.equals(p) || path.startsWith(p.endsWith("/") ? p : p + "/"))) {
            String query = request.getUriInfo().getRequestUri().getRawQuery();
            request.abortWith(Response.ok().header("HX-Redirect", path + (query == null ? "" : "?" + query)).build());
        }
    }
}
