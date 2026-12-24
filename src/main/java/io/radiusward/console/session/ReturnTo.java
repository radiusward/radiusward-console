/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * The page someone asked for before signing in, kept in a short-lived cookie while they sign in (password, then
 * perhaps a code or a new password) and opened once they are in. Only the console's own pages: a path of its own,
 * never another site ({@code //host}, {@code \}), a sign-in page, a static file or an API.
 */
public final class ReturnTo {

    public static final String COOKIE = "console-return-to";

    /** Long enough to sign in, with a code; a page asked for longer ago is not opened after all. */
    public static final Duration KEPT = Duration.ofMinutes(10);

    private static final Pattern PAGE = Pattern.compile("/[A-Za-z0-9][A-Za-z0-9/_.~%=&?+-]{0,500}");

    private ReturnTo() {}

    /** Whether {@code path} (with its query) is a page of the console to come back to. */
    public static boolean page(String path) {
        if (path == null || !PAGE.matcher(path).matches() || path.contains("//") || path.contains("..")) {
            return false;
        }
        for (String not : new String[] {"/login", "/logout", "/setup", "/reset", "/static", "/q/"}) {
            if (path.startsWith(not)) {
                return false;
            }
        }
        return true;
    }
}
