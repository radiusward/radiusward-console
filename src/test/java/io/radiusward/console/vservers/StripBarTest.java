/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A chart's bar shows the real share of what went wrong, however few there are. */
class StripBarTest {

    @Test
    void aQuietSliceIsSplitByItsRealShare() {
        StripBar quiet = StripBar.of(4, 1, 400);
        assertEquals(StripBar.LEAST, quiet.good() + quiet.bad(), 1e-9);
        assertEquals(0.2, quiet.bad() / (quiet.good() + quiet.bad()), 1e-9);
    }

    @Test
    void theHighestSliceFillsTheChart() {
        StripBar busy = StripBar.of(300, 100, 400);
        assertEquals(22.5, busy.good(), 1e-9);
        assertEquals(7.5, busy.bad(), 1e-9);
    }

    @Test
    void oneAmongManyIsStillALineOnEitherSide() {
        assertEquals(StripBar.LINE, StripBar.of(999, 1, 1000).bad(), 1e-9);
        assertEquals(StripBar.LINE, StripBar.of(1, 999, 1000).good(), 1e-9);
    }

    @Test
    void whatIsAllOfOneKindHasNoOther() {
        assertArrayEquals(new String[] {"0.00", "30.00", "30.00", "0.00"}, StripBar.of(7, 0, 7).drawn());
        assertArrayEquals(new String[] {"0.00", "0.00", "0.00", "30.00"}, StripBar.of(0, 7, 7).drawn());
        assertArrayEquals(new String[] {"30.00", "0.00", "30.00", "0.00"}, StripBar.of(0, 0, 7).drawn());
    }
}
