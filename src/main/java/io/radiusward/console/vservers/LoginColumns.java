/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Which of the later columns the table has: {@code protocol} and {@code command} (ADR 0058, amended), {@code
 * server_id}, {@code method} and {@code nas_port_type}; {@code decided}: {@code store}, {@code groups} and {@code
 * reply_summary}, added together. A table of an older RADIUS server lacks some; the page shows what there is.
 */
record LoginColumns(boolean protocol, boolean command, boolean serverId, boolean method, boolean nasPortType,
        boolean decided, boolean oneTimeCode, boolean where) {

    static final LoginColumns ALL = new LoginColumns(true, true, true, true, true, true, true, true);

    /** A table from before {@code nas_port_id} and {@code called_station_id}. */
    LoginColumns(boolean protocol, boolean command, boolean serverId, boolean method, boolean nasPortType,
            boolean decided, boolean oneTimeCode) {
        this(protocol, command, serverId, method, nasPortType, decided, oneTimeCode, false);
    }

    /** Logins only: a TACACS+ authorization has a command. */
    String logins() {
        return command ? "command IS NULL" : "true";
    }

    /** TACACS+ authorizations of a command (not a shell's start): with {@code kind=commands}, the denied ones. */
    String commands() {
        return command ? "command IS NOT NULL AND command <> 'shell'" : "false";
    }

    String select() {
        return "SELECT id, authdate, username, calling_station_id, nas, virtual_server, "
                + (protocol ? "protocol" : "'radius'") + ", reply, reason, "
                + (serverId ? "server_id" : "NULL::integer") + ", " + (method ? "method" : "NULL::text") + ", "
                + (nasPortType ? "nas_port_type" : "NULL::text") + ", "
                + (decided ? "store, groups, reply_summary" : "NULL::text, NULL::text, NULL::text") + ", "
                + (oneTimeCode ? "one_time_code" : "NULL::boolean") + ", " + (command ? "command" : "NULL::text")
                + ", " + (where ? "nas_port_id, called_station_id" : "NULL::text, NULL::text") + " FROM auth_log";
    }

    static LoginColumns of(Connection c) throws SQLException {
        java.util.Set<String> have = new java.util.HashSet<>();
        try (PreparedStatement st = c.prepareStatement("SELECT attname FROM pg_attribute WHERE attrelid ="
                + " to_regclass('auth_log') AND attnum > 0 AND NOT attisdropped")) {
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    have.add(r.getString(1));
                }
            }
        }
        return new LoginColumns(have.contains("protocol"), have.contains("command"), have.contains("server_id"),
                have.contains("method"), have.contains("nas_port_type"),
                have.contains("store") && have.contains("groups") && have.contains("reply_summary"),
                have.contains("one_time_code"), have.contains("nas_port_id") && have.contains("called_station_id"));
    }
}
