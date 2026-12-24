/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The read-only check of the accounting database (notes/architecture.md 1.13), against PostgreSQL. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class AccountingDatabaseTest {

    @Test
    void anOwnerOrAGrantThatMayWriteIsNamedAndAReadOnlyUserIsNot() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("accounting_test");
        TestDatabase.sql(db, "CREATE TABLE tacacs_accounting (event_id uuid PRIMARY KEY);"
                + " CREATE TABLE auth_log (id bigserial PRIMARY KEY); CREATE TABLE something_else (id int)");
        try (Connection c = db.getConnection()) {
            AccountingDatabase.Access owner = AccountingDatabase.access(c);
            assertEquals(List.of("auth_log", "tacacs_accounting"), owner.found(), "only the tables the console reads");
            assertEquals(owner.found(), owner.writable(), "their owner may write them: named");
        }
        String reader = "accounting_reader_test";
        try {
            TestDatabase.sql(db, "DROP ROLE IF EXISTS " + reader + "; CREATE ROLE " + reader + " LOGIN PASSWORD 'r';"
                    + " GRANT USAGE ON SCHEMA accounting_test TO " + reader + ";"
                    + " GRANT SELECT ON ALL TABLES IN SCHEMA accounting_test TO " + reader);
        } catch (Exception e) {
            return; // the test user may not create roles: the owner's case above is checked
        }
        try (Connection c = db.getConnection(reader, "r")) {
            AccountingDatabase.Access read = AccountingDatabase.access(c);
            assertEquals(reader, read.user());
            assertEquals(List.of("auth_log", "tacacs_accounting"), read.found());
            assertTrue(read.writable().isEmpty(), "SELECT only: nothing to warn about");
            c.setReadOnly(true);
            try (Statement st = c.createStatement()) {
                assertThrows(SQLException.class, () -> st.execute("INSERT INTO auth_log DEFAULT VALUES"),
                        "a read-only connection refuses a write even before the grants");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA accounting_test CASCADE; DROP ROLE IF EXISTS " + reader);
        }
    }
}
