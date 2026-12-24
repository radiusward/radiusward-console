/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** NAS clients in the navigation (Network): every virtual server's, in one list; each is changed in its virtual server. */
@ApplicationScoped
public class NasModule implements ConsoleModule {

    @Override
    public String id() {
        return "nas";
    }

    @Override
    public String label() {
        return "NAS clients";
    }

    @Override
    public String path() {
        return "/nas";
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
        return "nas";
    }

    @Override
    public int order() {
        return 310;
    }
}
