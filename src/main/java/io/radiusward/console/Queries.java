/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.TemplateExtension;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Text in a link: {@code {reason.asQuery}} is safe behind {@code ?reason=}, whatever it holds. */
@TemplateExtension
public final class Queries {

    private Queries() {}

    public static String asQuery(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
