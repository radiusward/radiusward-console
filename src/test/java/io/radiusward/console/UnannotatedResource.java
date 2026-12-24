/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;

/** A page someone forgot to protect (tests only): quarkus.security.jaxrs.deny-unannotated-endpoints keeps it shut. */
@Path("/forgotten-annotation")
public class UnannotatedResource {

    @GET
    public String open() {
        return "should never be seen";
    }
}
