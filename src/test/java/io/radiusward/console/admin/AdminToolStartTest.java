/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The admin tool as it is started: the console's own settings, its database, brought up to date when it is empty. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class AdminToolStartTest {

    private static final String SCHEMA = "admin_tool_test";

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int start(String... args) throws Exception {
        out.reset();
        err.reset();
        return AdminTool.start(AdminTool.config(), List.of(args), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void theFirstAdminOnAnEmptyDatabase() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty(SCHEMA);
        Map<String, String> given = Map.of(
                "quarkus.datasource.jdbc.url", System.getenv("CONSOLE_TEST_DB_URL") + "?currentSchema=" + SCHEMA,
                "quarkus.datasource.username", System.getenv("CONSOLE_TEST_DB_USER"),
                "quarkus.datasource.password", System.getenv("CONSOLE_TEST_DB_PASSWORD"),
                "console.password.temporary-valid", "12H");
        Map<String, String> before = new java.util.HashMap<>();
        given.keySet().forEach(k -> before.put(k, System.getProperty(k)));
        try {
            given.forEach(System::setProperty);
            assertEquals(0, start("list"), err.toString(StandardCharsets.UTF_8));
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("No active admin: create one"), out.toString());
            assertEquals(0, start("create", "root1", "--role", "admin", "--email", "root1@example.org"));
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("works for one login within 12 hours"), out.toString());
            assertEquals(1, start("create", "root1", "--role", "admin"), "a second start finds the first one's work");
            assertEquals(0, start("list"));
            String list = out.toString(StandardCharsets.UTF_8);
            assertTrue(list.contains("root1") && list.contains("root1@example.org") && !list.contains("No active admin"), list);
        } finally {
            before.forEach((k, v) -> {
                if (v == null) {
                    System.clearProperty(k);
                } else {
                    System.setProperty(k, v);
                }
            });
            TestDatabase.sql(db, "DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }
}
