/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.accounting;

import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import io.quarkus.arc.InjectableInstance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * What the RADIUS servers wrote to PostgreSQL, read-only (notes/architecture.md 1.13): the sink's tables and the
 * authentication log. {@link #available()} is false without {@code RADIUSWARD_ACCOUNTING_DB_URL}; every connection is
 * read-only.
 */
@ApplicationScoped
public class AccountingDatabase {

    /** The tables the console reads, when they exist: the sink's and the authentication log. */
    public static final List<String> TABLES =
            List.of("accounting_session", "accounting_event", "tacacs_accounting", "auth_log");

    @Inject
    @DataSource("accounting")
    InjectableInstance<AgroalDataSource> source;

    @ConfigProperty(name = "quarkus.datasource.accounting.jdbc.url")
    Optional<String> url;

    /** Whether it is configured: a URL given. */
    public boolean available() {
        return url.isPresent() && !url.get().isBlank() && source.getHandle().getBean().isActive();
    }

    /** Where it is, without credentials or options: {@code host:port/database}. */
    public String where() {
        return url.orElse("").replaceFirst("^jdbc:postgresql://", "").replaceAll("[?;].*", "");
    }

    /** A read-only connection; only when {@link #available()}. */
    public Connection connection() throws SQLException {
        Connection c = source.get().getConnection();
        c.setReadOnly(true);
        return c;
    }

    /**
     * How the user stands with the tables the console reads: those that exist, and those it may change (INSERT,
     * UPDATE, DELETE or TRUNCATE, by a grant or as their owner) — none, for a read-only user.
     */
    public record Access(String user, List<String> found, List<String> writable) {}

    public Access access() throws SQLException {
        try (Connection c = connection()) {
            return access(c);
        }
    }

    /** {@link #access()} over {@code c}: the tables the console reads in its schemas. */
    static Access access(Connection c) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT current_user, c.relname,"
                        + " has_table_privilege(c.oid, 'INSERT') OR has_table_privilege(c.oid, 'UPDATE')"
                        + " OR has_table_privilege(c.oid, 'DELETE') OR has_table_privilege(c.oid, 'TRUNCATE')"
                        + " FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                        + " WHERE n.nspname = ANY (current_schemas(false)) AND c.relkind IN ('r', 'p')"
                        + " AND c.relname = ANY (?) ORDER BY c.relname")) {
            st.setQueryTimeout(5);
            st.setArray(1, c.createArrayOf("text", TABLES.toArray()));
            List<String> found = new ArrayList<>();
            List<String> writable = new ArrayList<>();
            String user = null;
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    user = r.getString(1);
                    found.add(r.getString(2));
                    if (r.getBoolean(3)) {
                        writable.add(r.getString(2));
                    }
                }
            }
            if (user == null) {
                try (PreparedStatement u = c.prepareStatement("SELECT current_user");
                        ResultSet r = u.executeQuery()) {
                    user = r.next() ? r.getString(1) : "";
                }
            }
            return new Access(user, List.copyOf(found), List.copyOf(writable));
        }
    }
}
