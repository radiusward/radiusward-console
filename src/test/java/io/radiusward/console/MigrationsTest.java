/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class MigrationsTest {

    private static String one(PGSimpleDataSource db, String query) throws Exception {
        try (Connection c = db.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery(query)) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** The newest migration's version, from the files (V<n>__…sql). */
    private static String latest() throws Exception {
        try (var files = java.nio.file.Files.list(java.nio.file.Path.of("src/main/resources/db/migration"))) {
            return Integer.toString(files.map(f -> f.getFileName().toString())
                    .filter(f -> f.matches("V\\d+__.*\\.sql"))
                    .mapToInt(f -> Integer.parseInt(f.substring(1, f.indexOf("__"))))
                    .max()
                    .orElseThrow());
        }
    }

    // the version column is text ("9" > "10"): the last migration applied is the one with the highest rank
    @Test
    void anEmptyDatabaseGetsEveryVersion() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("migrations_empty");
        assertEquals(latest(), one(db, "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1"));
        assertEquals("0", one(db, "SELECT count(*) FROM console_audit"));
    }

    @Test
    void aDatabaseFromBeforeMigrationsIsTakenOverAndKeepsItsOperators() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("migrations_existing");
        String v1;
        try (var in = MigrationsTest.class.getResourceAsStream("/db/migration/V1__base.sql")) {
            v1 = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        TestDatabase.sql(db, v1);
        TestDatabase.sql(db, "INSERT INTO console_users VALUES ('ada', '$2a$12$x', 'admin')");
        TestDatabase.flyway(db, "migrations_existing").migrate();
        assertEquals("active", one(db, "SELECT status FROM console_users WHERE name = 'ada'"));
        assertEquals("0", one(db, "SELECT failed_logins FROM console_users WHERE name = 'ada'"));
        assertEquals(latest(), one(db, "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1"));
    }
}
