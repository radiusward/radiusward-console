/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** A {@link LoginFilter} as the {@code WHERE} of a query on the authentication log, and its values. */
final class LoginWhere {

    private LoginWhere() {}

    static final String SSID = "substring(called_station_id from"
            + " '^(?:(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}):(.+)$')";

    /**
     * {@code WHERE …} for {@code f} between {@code since} and {@code until}, its values added to {@code args}: logins only
     * (not TACACS+ commands); a search matches the user, or the device's MAC however it is written.
     */
    static String where(LoginColumns cols, LoginFilter f, Instant since, Instant until, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE " + (f.kind().equals("commands") ? cols.commands() : cols.logins())
                + " AND authdate >= ? AND authdate < ?");
        args.add(Timestamp.from(since));
        args.add(Timestamp.from(until));
        if (!f.q().isEmpty()) {
            whereSearched(w, cols, f.q(), args);
        }
        whereIs(w, "virtual_server", f.vs(), args);
        whereIs(w, "nas", f.nas(), args);
        whereKind(w, cols, f.kind(), args);
        if (f.result().equals("without-code")) {
            // accepted without a one-time code; a log from before the column says nothing about codes
            w.append(cols.oneTimeCode() ? " AND reply = 'Access-Accept' AND one_time_code = false" : " AND false");
        } else if (!f.result().isEmpty()) {
            whereIs(w, "reply", f.result().equals("rejected") ? "Access-Reject" : "Access-Accept", args);
        }
        whereIs(w, "reason", f.reason(), args);
        if (cols.decided()) {
            whereDecided(w, f, args);
        }
        whereIs(w, "username", f.user(), args); // one user exactly, not every name that holds the word
        whereIs(w, "calling_station_id", f.device(), args); // one device exactly: a group's attempts
        if (cols.where()) {
            whereIs(w, SSID, f.ssid(), args);
        } else if (!f.ssid().isEmpty()) {
            w.append(" AND false");
        }
        switch (f.why()) { // the reasons as the servers word them
            case "password" -> w.append(" AND reply = 'Access-Reject' AND reason LIKE 'wrong password%'");
            case "unknown" -> w.append(" AND reply = 'Access-Reject' AND reason LIKE 'user not in any store%'");
            default -> {
                // any
            }
        }
        return w.toString();
    }

    /** {@code column} is {@code value} exactly; an empty value asks for nothing. */
    private static void whereIs(StringBuilder w, String column, String value, List<Object> args) {
        if (!value.isEmpty()) {
            w.append(" AND ").append(column).append(" = ?");
            args.add(value);
        }
    }

    /**
     * The search: the user, the device's MAC however written, where it connected (the SSID or the switch port) and the
     * groups it matched, so a group's logins are found by its name.
     */
    private static void whereSearched(StringBuilder w, LoginColumns cols, String q, List<Object> args) {
        w.append(" AND (username ILIKE ?");
        args.add(like(q));
        String mac = q.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        if (mac.length() >= 4 && mac.length() <= 12 && q.matches("[0-9A-Fa-f:.\\- ]+")) {
            w.append(" OR lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) LIKE ?");
            args.add("%" + mac + "%");
        }
        if (cols.where()) {
            w.append(" OR called_station_id ILIKE ? OR nas_port_id ILIKE ?");
            args.add(like(q));
            args.add(like(q));
        }
        if (cols.decided()) {
            w.append(" OR groups ILIKE ?");
            args.add(like(q));
        }
        w.append(")");
    }

    /** How the device connected, or the protocol it was; a log without the column cannot say. */
    private static void whereKind(StringBuilder w, LoginColumns cols, String kind, List<Object> args) {
        switch (kind) {
            case "", "commands" -> {
                // any login; the commands are a table's rows of their own
            }
            case "wifi" -> wherePort(w, cols, "Wireless-802.11", args);
            case "wired" -> wherePort(w, cols, "Ethernet", args);
            case "virtual" -> wherePort(w, cols, "Virtual", args);
            case "mac" -> // the device's MAC as its user name: MAC authentication
                w.append(" AND length(regexp_replace(username, '[^0-9A-Fa-f]', '', 'g')) = 12"
                        + " AND lower(regexp_replace(username, '[^0-9A-Fa-f]', '', 'g'))"
                        + " = lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g'))");
            default -> {
                if (cols.protocol()) {
                    whereIs(w, "protocol", kind, args);
                } else if (kind.equals("tacacs")) {
                    w.append(" AND false"); // an older log marks no TACACS+ row
                }
            }
        }
    }

    private static void wherePort(StringBuilder w, LoginColumns cols, String type, List<Object> args) {
        if (cols.nasPortType()) {
            whereIs(w, "nas_port_type", type, args);
        } else {
            w.append(" AND false"); // an older log does not say
        }
        if (cols.protocol()) {
            w.append(" AND protocol = 'radius'");
        }
    }

    /** The Authorization tab's rows: one group exactly, and what they were sent back exactly, the address left out. */
    private static void whereDecided(StringBuilder w, LoginFilter f, List<Object> args) {
        if (f.inGroup().equals(LoginFilter.NONE)) {
            w.append(" AND (groups IS NULL OR groups = '')");
        } else {
            whereIs(w, "groups", f.inGroup(), args);
        }
        String shown = "coalesce(regexp_replace(coalesce(reply_summary, ''), '( · )?IP [0-9a-fA-F.:]+', ''), '')";
        if (f.gave().equals(LoginFilter.NONE)) {
            w.append(" AND " + shown + " = ''");
        } else {
            whereIs(w, shown, f.gave(), args);
        }
    }

    private static String like(String q) {
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    static int bind(PreparedStatement st, List<Object> args) throws SQLException {
        int i = 1;
        for (Object a : args) {
            if (a instanceof Timestamp t) {
                st.setTimestamp(i++, t);
            } else if (a instanceof Long l) {
                st.setLong(i++, l);
            } else {
                st.setString(i++, String.valueOf(a));
            }
        }
        return i;
    }
}
