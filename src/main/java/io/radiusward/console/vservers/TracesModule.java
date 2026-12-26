/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** Traces in the navigation: the running ones, and every login they caught step by step. */
@ApplicationScoped
public class TracesModule implements ConsoleModule {

    @Override
    public String id() {
        return "traces";
    }

    @Override
    public String label() {
        return "Traces";
    }

    @Override
    public String path() {
        return "/traces";
    }

    @Override
    public String role() {
        return Roles.VIEWER;
    }

    @Override
    public String group() {
        return "Monitor";
    }

    @Override
    public String icon() {
        return "traces";
    }

    @Override
    public int order() {
        return 125;
    }
}
