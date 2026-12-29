/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Where accounting records go and how they fare (notes/server-plan.md, D1 and D2): each sink as the cluster keeps it
 * ({@code GET /sinks}: required, detached, how far behind), and how long the PostgreSQL sink keeps records
 * ({@code sink_settings} in its database). Read-only.
 */
@ApplicationScoped
public class SinkHealth {

    @RestClient
    LoadedApi api;

    @Inject
    AccountingDatabase db;

    static final String NO_CLUSTER = "The cluster does not answer the RADIUS servers: they cannot say how the sinks fare.";

    /** A sink as the cluster keeps it. */
    public record Sink(String name, boolean required, boolean detached, boolean resync, long behindBytes,
            boolean caughtUp, boolean leaseHeld) {

        /** Its state in words: caught up, behind (with how much), detached or resyncing. */
        public String stateText() {
            if (detached) {
                return "detached: it gets nothing until it is attached again";
            }
            if (resync) {
                return "being written again from the start (resync)";
            }
            return caughtUp ? "caught up" : behind() + " of the log behind";
        }

        public String behind() {
            return behindBytes < 1024 ? behindBytes + " B" : behindBytes < 1_048_576
                    ? String.format(Locale.ROOT, "%.0f KB", behindBytes / 1024.0)
                    : String.format(Locale.ROOT, "%.1f MB", behindBytes / 1_048_576.0);
        }

        /** Whether it is in the state that holds answers back when it goes on long enough: required and behind. */
        public boolean holdsBack() {
            return required && !caughtUp && !detached;
        }

        public String tone() {
            return detached || holdsBack() ? "bad" : !caughtUp || resync ? "warn" : "ok";
        }
    }

    /** How long a PostgreSQL sink keeps records; {@code 0} seconds: for good. */
    public record Kept(String sink, String mode, long eventsSeconds, long sessionsSeconds, long tacacsSeconds) {

        public String eventsText() {
            return "sessions".equals(mode) ? "not kept (sessions only)" : duration(eventsSeconds);
        }

        public String sessionsText() {
            return duration(sessionsSeconds);
        }

        public String tacacsText() {
            return duration(tacacsSeconds);
        }

        /** "90 days", "kept for good", "12 hours". */
        static String duration(long seconds) {
            if (seconds <= 0) {
                return "for good";
            }
            if (seconds % 86_400 == 0) {
                long d = seconds / 86_400;
                return d + (d == 1 ? " day" : " days");
            }
            long h = Math.max(1, seconds / 3600);
            return h + (h == 1 ? " hour" : " hours");
        }
    }

    /** The sinks (empty with {@code problem} when the servers do not say), and what each PostgreSQL sink keeps. */
    public record Health(List<Sink> sinks, String problem, List<Kept> kept, String keptProblem) {

        /** The RADIUS servers answer the console, but the cluster does not answer them. */
        public boolean clusterSilent() {
            return NO_CLUSTER.equals(problem);
        }

        public boolean anyHoldsBack() {
            return sinks.stream().anyMatch(Sink::holdsBack);
        }

        public boolean allCaughtUp() {
            return sinks.stream().allMatch(Sink::caughtUp);
        }
    }

    public Health read() {
        List<Sink> sinks = new ArrayList<>();
        String problem = null;
        try (Response r = api.sinks()) {
            if (r.getStatus() == 404) {
                problem = "The RADIUS servers are from before GET /sinks: they do not say how the sinks fare.";
            } else if (r.getStatus() == 503) {
                problem = NO_CLUSTER;
            } else if (r.getStatus() != 200) {
                problem = "The RADIUS servers did not say how the sinks fare (" + r.getStatus() + ").";
            } else {
                JsonArray a = new JsonObject(r.readEntity(String.class)).getJsonArray("sinks", new JsonArray());
                for (int i = 0; i < a.size(); i++) {
                    JsonObject o = a.getJsonObject(i);
                    sinks.add(new Sink(o.getString("name", ""), o.getBoolean("required", false),
                            o.getBoolean("detached", false), o.getBoolean("resync", false),
                            o.getLong("behindBytes", 0L), o.getBoolean("caughtUp", false),
                            o.getBoolean("leaseHeld", false)));
                }
            }
        } catch (RuntimeException e) { // no answer (ProcessingException), or one that is not JSON
            problem = Answer.NO_ANSWER;
        }
        List<Kept> kept = new ArrayList<>();
        String keptProblem = null;
        if (db.available()) {
            try (Connection c = db.connection()) {
                if (TacacsLog.exists(c, "sink_settings")) {
                    kept.addAll(kept(c));
                } else {
                    keptProblem = "The PostgreSQL sink is from before it records its retention (sink_settings).";
                }
            } catch (SQLException e) {
                db.failed("SinkHealth.read", e);
                keptProblem = Sessions.problem(e);
            }
        }
        return new Health(List.copyOf(sinks), problem, List.copyOf(kept), keptProblem);
    }

    /** Only what each PostgreSQL sink keeps, without asking the servers; empty when it cannot be read. */
    public List<Kept> retention() {
        if (!db.available()) {
            return List.of();
        }
        try (Connection c = db.connection()) {
            return TacacsLog.exists(c, "sink_settings") ? List.copyOf(kept(c)) : List.of();
        } catch (SQLException e) {
            db.failed("SinkHealth.retention", e);
            return List.of();
        }
    }

    static List<Kept> kept(Connection c) throws SQLException {
        List<Kept> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT sink, mode, events_retention_seconds,"
                + " sessions_retention_seconds, tacacs_retention_seconds FROM sink_settings ORDER BY sink")) {
            st.setQueryTimeout(5);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Kept(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5)));
                }
            }
        }
        return out;
    }
}
