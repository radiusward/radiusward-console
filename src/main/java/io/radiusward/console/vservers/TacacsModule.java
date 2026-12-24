/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** TACACS+ in the navigation: the rules file the RADIUS servers run (S5). */
@ApplicationScoped
public class TacacsModule implements ConsoleModule {

    @Override
    public String id() {
        return "tacacs";
    }

    @Override
    public String label() {
        return "TACACS+";
    }

    @Override
    public String path() {
        return "/tacacs";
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
        return "tacacs";
    }

    @Override
    public int order() {
        return 340;
    }
}
