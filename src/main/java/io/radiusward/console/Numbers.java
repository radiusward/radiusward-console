/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.qute.TemplateExtension;
import java.util.Locale;

/** Numbers as people read them in a page: {@code {n.grouped}} writes 500000 as 500,000. */
@TemplateExtension
public final class Numbers {

    private Numbers() {}

    public static String grouped(long n) {
        return String.format(Locale.ENGLISH, "%,d", n);
    }

    public static String grouped(int n) {
        return grouped((long) n);
    }
}
