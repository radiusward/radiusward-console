/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.csrf.reactive.runtime.CsrfTokenParameterProvider;
import io.radiusward.console.common.FormTokenSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * The forms' token from Quarkus' CSRF protection (quarkus-rest-csrf), which checks it on every form POST. Templates
 * reach it as {@code inject:formToken}.
 */
@ApplicationScoped
public class CsrfFormToken implements FormTokenSource {

    @Inject
    CsrfTokenParameterProvider csrf;

    @Override
    public String parameterName() {
        return csrf.getParameterName();
    }

    @Override
    public String token() {
        return csrf.getToken();
    }
}
