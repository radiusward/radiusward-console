/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import java.util.regex.Pattern;

/** E-mail addresses as admins type them: one address, no display name, at most 254 characters. */
public final class EmailAddresses {

    /** Deliberately plain: something@domain.tld, no spaces, no angle brackets or commas (one address, no header tricks). */
    private static final Pattern ADDRESS = Pattern.compile("[^\\s@<>,;\"()\\\\]+@[^\\s@<>,;\"()\\\\]+\\.[^\\s@<>,;\"()\\\\.]{2,}");

    private EmailAddresses() {}

    /** The address as stored: trimmed; {@code null} for none. */
    public static String clean(String typed) {
        return typed == null || typed.isBlank() ? null : typed.strip();
    }

    /** Why the (cleaned) address can't be used, or {@code null} if it can; no address is fine. */
    public static String problemWith(String address) {
        if (address == null) {
            return null;
        }
        if (address.length() > 254) {
            return "an e-mail address has at most 254 characters";
        }
        if (address.chars().anyMatch(Character::isISOControl) || !ADDRESS.matcher(address).matches()) {
            return "that is not an e-mail address (like name@example.org)";
        }
        return null;
    }
}
