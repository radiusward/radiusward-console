/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import java.sql.Connection;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * A schema of its own in the test database named by {@code CONSOLE_TEST_DB_URL} (with {@code CONSOLE_TEST_DB_USER}
 * and {@code CONSOLE_TEST_DB_PASSWORD}), dropped and made again for each test.
 */
public final class TestDatabase {

    private TestDatabase() {}

    /** An empty schema. */
    public static PGSimpleDataSource empty(String schema) throws Exception {
        PGSimpleDataSource db = new PGSimpleDataSource();
        db.setUrl(System.getenv("CONSOLE_TEST_DB_URL") + "?currentSchema=" + schema);
        db.setUser(System.getenv("CONSOLE_TEST_DB_USER"));
        db.setPassword(System.getenv("CONSOLE_TEST_DB_PASSWORD"));
        sql(db, "DROP SCHEMA IF EXISTS " + schema + " CASCADE; CREATE SCHEMA " + schema);
        return db;
    }

    /** A schema brought up to date by the console's migrations, as at start. */
    public static PGSimpleDataSource migrated(String schema) throws Exception {
        PGSimpleDataSource db = empty(schema);
        flyway(db, schema).migrate();
        return db;
    }

    /** Flyway as the console configures it in production. */
    public static Flyway flyway(PGSimpleDataSource db, String schema) {
        return Flyway.configure()
                .dataSource(db)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load();
    }

    public static void sql(PGSimpleDataSource db, String statement) throws Exception {
        try (Connection c = db.getConnection();
                Statement s = c.createStatement()) {
            s.execute(statement);
        }
    }
}
