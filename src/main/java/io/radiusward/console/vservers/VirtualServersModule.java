/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** Virtual servers in the navigation (Network): every role reads them; changing them comes later. */
@ApplicationScoped
public class VirtualServersModule implements ConsoleModule {

    @Override
    public String id() {
        return "vservers";
    }

    @Override
    public String label() {
        return "Virtual servers";
    }

    @Override
    public String path() {
        return "/vservers";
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
        return "vserver";
    }

    @Override
    public int order() {
        return 300;
    }
}
