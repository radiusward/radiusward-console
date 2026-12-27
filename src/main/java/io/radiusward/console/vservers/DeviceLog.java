/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the authentication log in PostgreSQL ({@code auth_log}, read-only) says of devices (Users → Devices): the MACs
 * refused as unknown on the virtual servers that ask the store — only those, so a guest portal's MAC probes never
 * show up — when each registered device was last let in and where, and which person a MAC also logged in as (802.1X:
 * a phone or laptop, not a device to register).
 */
@ApplicationScoped
public class DeviceLog {

    /** A MAC address in any notation, as the log holds User-Names. */
    static final String MAC = "^([0-9a-fA-F]{12}|([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}|[0-9a-fA-F]{4}\\.[0-9a-fA-F]{4}\\.[0-9a-fA-F]{4})$";

    @Inject
    AccountingDatabase db;

    /** A MAC refused as unknown: how often and where last, and the person it also logged in as, if any. */
    public record Refused(String mac, long times, Instant last, String nas, String port, String virtualServer,
            String person) {

        public String lastText() {
            return Times.dayTime(last);
        }

        /** As the Add device form takes it: {@code aa:bb:cc:dd:ee:ff}. */
        public String macText() {
            return colons(mac);
        }
    }

    /** Where a device was last let in. */
    public record Seen(Instant at, String nas, String port) {

        public String atText() {
            return Times.dayTime(at);
        }
    }

    /** The 12 hex digits of a MAC address in any notation, lower case; {@code null} if it is none. */
    static String hex(String text) {
        String t = text == null ? "" : text.strip();
        return t.matches(MAC) ? t.replaceAll("[^0-9A-Fa-f]", "").toLowerCase(java.util.Locale.ROOT) : null;
    }

    /** A name as the pages show it: a MAC address as {@code aa:bb:cc:dd:ee:ff}, any other name as it is. */
    static String shown(String name) {
        String hex = hex(name);
        return hex == null ? name : colons(hex);
    }

    static String colons(String hex) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            b.append(i == 0 ? "" : ":").append(hex, i, i + 2);
        }
        return b.toString();
    }

    /**
     * The MACs refused as "user not in any store" in the last {@code days} on {@code virtualServers}, newest first, at
     * most {@code limit}; none of {@code registered} (12 hex digits). Empty without the log.
     */
    public List<Refused> refused(List<String> virtualServers, java.util.Set<String> registered, int days, int limit) {
        if (!db.available() || virtualServers.isEmpty()) {
            return List.of();
        }
        try (Connection c = db.connection()) {
            List<Refused> out = refused(c, virtualServers, registered, Instant.now().minus(Duration.ofDays(days)), limit);
            Map<String, String> people = people(c, out.stream().map(Refused::mac).toList(), Instant.now()
                    .minus(Duration.ofDays(30)));
            return out.stream().map(r -> new Refused(r.mac(), r.times(), r.last(), r.nas(), r.port(), r.virtualServer(),
                    people.get(r.mac()))).toList();
        } catch (SQLException e) {
            db.failed("DeviceLog.refused", e);
            return List.of();
        }
    }

    static List<Refused> refused(Connection c, List<String> virtualServers, java.util.Set<String> registered,
            Instant since, int limit) throws SQLException {
        String sql = "SELECT h, count(*), max(authdate), (array_agg(nas ORDER BY authdate DESC))[1],"
                + " (array_agg(nas_port_id ORDER BY authdate DESC))[1], (array_agg(virtual_server ORDER BY authdate"
                + " DESC))[1] FROM (SELECT regexp_replace(lower(username), '[^0-9a-f]', '', 'g') AS h, authdate, nas,"
                + " nas_port_id, virtual_server FROM auth_log WHERE reply = 'Access-Reject' AND reason = 'user not in"
                + " any store' AND authdate >= ? AND virtual_server = ANY(?) AND username ~ ?) r WHERE NOT (h = ANY(?))"
                + " GROUP BY h ORDER BY max(authdate) DESC LIMIT ?";
        List<Refused> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(since));
            st.setArray(2, c.createArrayOf("text", virtualServers.toArray()));
            st.setString(3, MAC);
            st.setArray(4, c.createArrayOf("text", registered.toArray()));
            st.setInt(5, limit);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Refused(r.getString(1), r.getLong(2), r.getTimestamp(3).toInstant(), r.getString(4),
                            r.getString(5), r.getString(6), null));
                }
            }
        }
        return out;
    }

    /** The person each MAC (12 hex digits) logged in as last, by Calling-Station-Id, since {@code since}. */
    static Map<String, String> people(Connection c, List<String> macs, Instant since) throws SQLException {
        Map<String, String> out = new LinkedHashMap<>();
        if (macs.isEmpty()) {
            return out;
        }
        String sql = "SELECT DISTINCT ON (h) h, username FROM (SELECT regexp_replace(lower(calling_station_id),"
                + " '[^0-9a-f]', '', 'g') AS h, username, authdate FROM auth_log WHERE reply = 'Access-Accept'"
                + " AND authdate >= ? AND username !~ ? AND calling_station_id IS NOT NULL) a WHERE h = ANY(?)"
                + " ORDER BY h, authdate DESC";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(since));
            st.setString(2, MAC);
            Array a = c.createArrayOf("text", macs.toArray());
            st.setArray(3, a);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(r.getString(1), r.getString(2));
                }
            }
        }
        return out;
    }

    /** When and where each device (its name as stored) was last let in; empty without the log. */
    public Map<String, Seen> lastSeen(List<String> names) {
        if (!db.available() || names.isEmpty()) {
            return Map.of();
        }
        try (Connection c = db.connection()) {
            return lastSeen(c, names);
        } catch (SQLException e) {
            db.failed("DeviceLog.lastSeen", e);
            return Map.of();
        }
    }

    static Map<String, Seen> lastSeen(Connection c, List<String> names) throws SQLException {
        Map<String, Seen> out = new LinkedHashMap<>();
        String sql = "SELECT DISTINCT ON (username) username, authdate, nas, nas_port_id FROM auth_log"
                + " WHERE reply = 'Access-Accept' AND username = ANY(?) ORDER BY username, authdate DESC";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setArray(1, c.createArrayOf("text", names.toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(r.getString(1), new Seen(r.getTimestamp(2).toInstant(), r.getString(3), r.getString(4)));
                }
            }
        }
        return out;
    }

    /**
     * When and where each of {@code names} (devices as stored, never let in yet) was last refused as unknown in the last
     * 30 days on {@code virtualServers}, in whatever notation the NAS sent it; empty without the log.
     */
    public Map<String, Seen> lastRefused(List<String> virtualServers, List<String> names) {
        if (!db.available() || names.isEmpty() || virtualServers.isEmpty()) {
            return Map.of();
        }
        try (Connection c = db.connection()) {
            return lastRefused(c, virtualServers, names, Instant.now().minus(Duration.ofDays(30)));
        } catch (SQLException e) {
            db.failed("DeviceLog.lastRefused", e);
            return Map.of();
        }
    }

    static Map<String, Seen> lastRefused(Connection c, List<String> virtualServers, List<String> names, Instant since)
            throws SQLException {
        Map<String, String> byHex = new LinkedHashMap<>();
        names.stream().filter(n -> hex(n) != null).forEach(n -> byHex.put(hex(n), n));
        Map<String, Seen> out = new LinkedHashMap<>();
        String sql = "SELECT DISTINCT ON (h) h, authdate, nas, nas_port_id FROM (SELECT regexp_replace(lower(username),"
                + " '[^0-9a-f]', '', 'g') AS h, authdate, nas, nas_port_id FROM auth_log WHERE reply = 'Access-Reject'"
                + " AND reason = 'user not in any store' AND authdate >= ? AND virtual_server = ANY(?) AND username ~ ?) r"
                + " WHERE h = ANY(?) ORDER BY h, authdate DESC";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(since));
            st.setArray(2, c.createArrayOf("text", virtualServers.toArray()));
            st.setString(3, MAC);
            st.setArray(4, c.createArrayOf("text", byHex.keySet().toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(byHex.get(r.getString(1)),
                            new Seen(r.getTimestamp(2).toInstant(), r.getString(3), r.getString(4)));
                }
            }
        }
        return out;
    }

    /** The person a MAC also logged in as in the last 30 days; {@code null} for none or without the log. */
    public String personOf(String mac) {
        String h = hex(mac);
        if (h == null || !db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            return people(c, List.of(h), Instant.now().minus(Duration.ofDays(30))).get(h);
        } catch (SQLException e) {
            db.failed("DeviceLog.personOf", e);
            return null;
        }
    }

    /** How often and where a MAC was refused as unknown in the last 7 days on {@code virtualServers}. */
    public Refused refusedOne(String mac, List<String> virtualServers) {
        String h = hex(mac);
        if (h == null || !db.available() || virtualServers.isEmpty()) {
            return null;
        }
        try (Connection c = db.connection()) {
            return refused(c, virtualServers, java.util.Set.of(), Instant.now().minus(Duration.ofDays(7)), 500)
                    .stream().filter(r -> r.mac().equals(h)).findFirst().orElse(null);
        } catch (SQLException e) {
            db.failed("DeviceLog.refusedOne", e);
            return null;
        }
    }
}
