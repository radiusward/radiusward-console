/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** Certificates in the navigation (Network): what the RADIUS servers show to devices and the CAs they trust (ADR 0076). */
@ApplicationScoped
public class CertificatesModule implements ConsoleModule {

    @Override
    public String id() {
        return "cert";
    }

    @Override
    public String label() {
        return "Certificates";
    }

    @Override
    public String path() {
        return "/certs";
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
        return "cert";
    }

    @Override
    public int order() {
        return 320;
    }
}
