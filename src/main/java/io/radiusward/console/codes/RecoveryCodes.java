/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import io.radiusward.console.session.SessionTokens;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Recovery codes: 10 per operator, each works once in place of a one-time code. Shown once, stored as hashes. */
public final class RecoveryCodes {

    public static final int COUNT = 10;
    /** Lower case only, nothing that looks alike (no i, l, o, 0, 1). */
    static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() {}

    /** New codes like {@code k7m4q-2xpre}: 10 letters and digits that can't be mistaken for each other (~50 bits). */
    public static List<String> newCodes() {
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            StringBuilder raw = new StringBuilder(11);
            for (int c = 0; c < 10; c++) {
                if (c == 5) {
                    raw.append('-');
                }
                raw.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            codes.add(raw.toString());
        }
        return codes;
    }

    /** What is stored: the hash of the code as typed, without case, spaces or the dash. */
    public static String hash(String code) {
        return SessionTokens.hash(normalise(code));
    }

    public static boolean looksLikeOne(String text) {
        return text != null && normalise(text).matches("[a-z0-9]{10}");
    }

    static String normalise(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
    }
}
