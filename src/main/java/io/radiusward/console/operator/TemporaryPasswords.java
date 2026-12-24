/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import java.security.SecureRandom;

/**
 * Random passwords and tokens to read out or copy: letters and digits that cannot be mistaken for each other (no 0/O,
 * 1/l/I), in groups of four. A 16-character temporary password carries about 92 bits.
 */
public final class TemporaryPasswords {

    static final String ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TemporaryPasswords() {}

    /** {@code groups} groups of four characters joined by dashes, e.g. {@code rT4w-q9Pz-X2mK-c7eA}. */
    public static String generate(int groups) {
        StringBuilder out = new StringBuilder(groups * 5);
        for (int g = 0; g < groups; g++) {
            if (g > 0) {
                out.append('-');
            }
            for (int i = 0; i < 4; i++) {
                out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
        }
        return out.toString();
    }

    /** A temporary password for an operator: 16 characters. */
    public static String password() {
        return generate(4);
    }
}
