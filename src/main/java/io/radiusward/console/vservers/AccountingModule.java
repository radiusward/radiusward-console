/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Accounting in the navigation: the committed record. */
@ApplicationScoped
public class AccountingModule implements ConsoleModule {

    @Override
    public String id() {
        return "accounting";
    }

    @Override
    public String label() {
        return "Accounting";
    }

    @Override
    public String path() {
        return "/accounting";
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
        return "accounting";
    }

    @Override
    public int order() {
        return 130;
    }
}
