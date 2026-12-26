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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * What the RADIUS servers wrote to PostgreSQL, read-only (notes/architecture.md 1.13): the sink's tables and the
 * authentication log. {@link #available()} is false without {@code RADIUSWARD_ACCOUNTING_DB_URL}; every connection is
 * read-only.
 */
@ApplicationScoped
public class AccountingDatabase {

    private static final Logger LOG = Logger.getLogger(AccountingDatabase.class);

    private static final String NO_TABLE = "42P01";
    private static final String NOT_A_VALUE = "22P02";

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

    /** After a query failed, how long its next failures of the same kind are not logged: a page refreshed is no news. */
    static final Duration QUIET = Duration.ofMinutes(10);

    private final Map<String, Instant> logged = new ConcurrentHashMap<>();

    /**
     * Notes in the console's log that a query failed. A page then shows what it can without its answer, which looks
     * like "nothing there": the log says that it is not. Not for a table that is not there yet (the RADIUS servers make
     * theirs when they first write) or a search PostgreSQL does not take.
     *
     * @param what whose query, such as {@code TraceLog.caught}
     */
    public void failed(String what, SQLException e) {
        String line = failed(what, e, Instant.now());
        if (line != null) {
            LOG.warn(line);
        }
    }

    /** The line to log at {@code now}; {@code null} for none. */
    String failed(String what, SQLException e, Instant now) {
        String state = e.getSQLState() == null ? "" : e.getSQLState();
        if (state.equals(NO_TABLE) || state.equals(NOT_A_VALUE)) {
            return null;
        }
        Instant last = logged.put(what + " " + state, now);
        if (last != null && last.plus(QUIET).isAfter(now)) {
            logged.put(what + " " + state, last);
            return null;
        }
        return "accounting database: " + what + " failed" + (state.isEmpty() ? "" : " (SQLSTATE " + state + ")") + ": "
                + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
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
