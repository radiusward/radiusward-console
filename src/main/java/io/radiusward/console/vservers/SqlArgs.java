/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** The values of a query put into its statement. */
final class SqlArgs {

    private SqlArgs() {}

    /** A text or number array bound as one parameter (the cached sums, sent with the query). */
    record SqlArray(String type, List<?> values) {}

    static int bind(PreparedStatement st, List<Object> args) throws SQLException {
        int i = 1;
        for (Object a : args) {
            if (a instanceof SqlArray arr) { // the cached sums: one array parameter each
                st.setArray(i++, st.getConnection().createArrayOf(arr.type(), arr.values().toArray()));
            } else {
                st.setObject(i++, a);
            }
        }
        return i;
    }
}
