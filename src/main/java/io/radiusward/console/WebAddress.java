/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

/** Addresses of other servers and of the console itself, as someone typed them into a setting. */
public final class WebAddress {

    private WebAddress() {}

    /** {@code address} without the slashes at its end, so a path can follow. */
    public static String withoutEndSlashes(String address) {
        int end = address.length();
        while (end > 0 && address.charAt(end - 1) == '/') {
            end--;
        }
        return address.substring(0, end);
    }
}
