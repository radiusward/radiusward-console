/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.accounting.AccountingDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The login log's CSV when its database does not answer: an error, never a file without rows. */
class LoginLogExportTest {

    private static LoginLog log(boolean available) {
        LoginLog log = new LoginLog();
        log.db = new AccountingDatabase() {
            @Override
            public boolean available() {
                return available;
            }

            @Override
            public Connection connection() throws SQLException {
                throw new SQLException("ERROR: canceling statement due to user request", "57014");
            }
        };
        return log;
    }

    private static final LoginLog.Filter ALL =
            new LoginLog.Filter("", "", "", "", "", "", "7d", null, null, null, "", "", "", false);

    @Test
    void aFailedReadIsSaidAndNotAnEmptyList() {
        LoginLog.Export failed = log(true).export(ALL, ZoneOffset.UTC, 10);
        assertFalse(failed.off());
        assertNotNull(failed.problem());
        jakarta.ws.rs.core.Response r = answer(true);
        assertEquals(503, r.getStatus());
        assertEquals(failed.problem(), r.getEntity());
        assertTrue(log(false).export(ALL, ZoneOffset.UTC, 10).off());
        assertEquals("no accounting database configured", answer(false).getEntity());
    }

    private static jakarta.ws.rs.core.Response answer(boolean available) {
        LoginsResource page = new LoginsResource();
        page.log = log(available);
        return page.export("", "", "", "", "", "", "7d", null, null, "", "", "");
    }
}
