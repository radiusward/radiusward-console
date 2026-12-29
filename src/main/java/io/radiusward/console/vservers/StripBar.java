/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.Locale;

/**
 * One bar of a chart over time, 30 units high: the good part on top of the bad one. The whole bar has a least height, so
 * a quiet slice is still seen and clicked, and its parts share it as they are: one reject among many is a thin line,
 * never a block.
 */
record StripBar(double good, double bad) {

    static final double HEIGHT = 30;

    /** The least height of a slice with anything in it. */
    static final double LEAST = 3;

    /** The least height of a part that is not empty: about a pixel. */
    static final double LINE = 0.5;

    static StripBar of(long good, long bad, long max) {
        long total = good + bad;
        if (total == 0 || max == 0) {
            return new StripBar(0, 0);
        }
        double all = Math.max(LEAST, HEIGHT * total / max);
        double red = bad == 0 ? 0 : good == 0 ? all : Math.clamp(all * bad / total, LINE, all - LINE);
        return new StripBar(all - red, red);
    }

    /** {@code [good y, good height, bad y, bad height]}, as the templates draw them. */
    String[] drawn() {
        return new String[] {text(HEIGHT - good - bad), text(good), text(HEIGHT - bad), text(bad)};
    }

    private static String text(double units) {
        return String.format(Locale.ROOT, "%.2f", units);
    }
}
