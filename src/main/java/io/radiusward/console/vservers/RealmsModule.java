/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** Realms and pools in the navigation (Network): proxy realms, home servers and IP pools, read-only (S13). */
@ApplicationScoped
public class RealmsModule implements ConsoleModule {

    @Override
    public String id() {
        return "realm";
    }

    @Override
    public String label() {
        return "Realms and pools";
    }

    @Override
    public String path() {
        return "/realms";
    }

    @Override
    public String role() {
        return Roles.VIEWER;
    }

    @Override
    public String group() {
        return "Network";
    }

    @Override
    public String icon() {
        return "realm";
    }

    @Override
    public int order() {
        return 330;
    }
}
