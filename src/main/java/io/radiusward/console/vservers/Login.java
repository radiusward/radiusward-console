/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;

/** One login: when, who, from which device, on which NAS and virtual server, by which protocol, the result. */
public record Login(long id, Instant at, String user, String device, String nas, String virtualServer,
        String protocol, boolean accepted, String reason, Integer serverId, String method, String nasPortType,
        String store, String groups, String replySummary, Boolean oneTimeCode, String command, String nasPortId,
        String calledStation) {

    /** The access point's MAC in Called-Station-Id ({@code A4-83-E7-00-11-22:staff}); {@code null} without one. */
    public String accessPoint() {
        if (calledStation == null || calledStation.isBlank()) {
            return null;
        }
        int colon = ssidColon();
        String ap = colon < 0 ? calledStation : calledStation.substring(0, colon);
        return ap.isBlank() ? null : Sessions.mac(ap); // one way of writing it, as Active sessions does
    }

    /** The SSID after the access point's MAC in Called-Station-Id, as access points send it; {@code null} without. */
    public String ssid() {
        int colon = ssidColon();
        return colon < 0 || colon + 1 >= calledStation.length() ? null : calledStation.substring(colon + 1);
    }

    /** The colon after a MAC written with dashes or none; a MAC written with colons has its SSID after the sixth. */
    private int ssidColon() {
        if (calledStation == null) {
            return -1;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^((?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}):")
                .matcher(calledStation);
        return m.find() ? m.end(1) : -1;
    }

    /** What Called-Station-Id names: a switch for a wired login, else an access point. */
    public String stationWord() {
        return "Ethernet".equals(nasPortType) ? "switch" : nasPortType != null
                && !nasPortType.startsWith("Wireless") && ssid() == null ? "device" : "access point";
    }

    /** Whether the request said where the device connected. */
    public boolean where() {
        return (nasPortId != null && !nasPortId.isBlank()) || accessPoint() != null;
    }

    /**
     * The reason for the list's badge: for a command check without "TACACS+ authorization of <command>:", which
     * the row shows under the user already ("denied by show-only of line 16").
     */
    public String reasonShort() {
        if (reason == null || command == null) {
            return reason;
        }
        String prefix = "TACACS+ authorization of " + command + ": ";
        return reason.startsWith(prefix) ? reason.substring(prefix.length()) : reason;
    }

    /** {@code user=…&reason=…}, encoded: the link from a grouped row to each of its attempts. */
    public String eachAttemptQuery() {
        return "user=" + java.net.URLEncoder.encode(user == null ? "" : user, java.nio.charset.StandardCharsets.UTF_8)
                + (device == null ? "" : "&device=" + java.net.URLEncoder.encode(device,
                        java.nio.charset.StandardCharsets.UTF_8))
                + (reason == null ? "" : "&reason=" + java.net.URLEncoder.encode(reason,
                        java.nio.charset.StandardCharsets.UTF_8))
                + (accepted ? "&result=accepted" : "&result=rejected");
    }

    /** What the device got, a session time in hours or minutes: {@code VLAN 130 · Session-Timeout 8 h}. */
    public String replySummaryText() {
        return readable(replySummary);
    }

    /** A reply summary as people read it: its seconds in hours or minutes ({@code Session-Timeout 8 h}). */
    static String readable(String replySummary) {
        if (replySummary == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<!\\d)(\\d{1,18}) s\\b").matcher(replySummary);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            long sec = Long.parseLong(m.group(1));
            m.appendReplacement(out, sec % 3600 == 0 ? sec / 3600 + " h" : sec % 60 == 0 ? sec / 60 + " min" : sec + " s");
        }
        m.appendTail(out);
        return out.toString();
    }

    /** A TACACS+ authorization of a command rather than a login. */
    public boolean commandCheck() {
        return command != null && !command.equals("shell");
    }

    /** The device logged in with its MAC as user name (MAC authentication). */
    public boolean macLogin() {
        String u = user == null ? "" : user.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        String d = device == null ? "" : device.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        return u.length() == 12 && u.equals(d);
    }

    /** What to do next about this reject's reason; {@code null} when there is nothing to add. */
    public String hint() {
        return accepted ? null : LoginHints.hintFor(reason);
    }

    /** The groups with a space after each comma, for the page. */
    public String groupsText() {
        return groups == null ? null : groups.replace(",", ", ");
    }

    /** The time; with its day when it is not today's, so a list over several days is not misread. */
    public String atText() {
        ZoneId zone = Times.zone();
        return at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone)) ? Times.clock(at)
                : Times.daySeconds(at); // seconds kept: to match a device's own log
    }

    /** {@code 21 Dec 2026 22:10:27}: the panel's full time. */
    public String fullText() {
        return Times.clockOrDay(at); // today's without the date, as every page
    }

    public String dayTimeText() {
        return Times.dayTime(at);
    }

    public boolean tacacs() {
        return "tacacs".equals(protocol);
    }

    public String kind() {
        return tacacs() ? "TACACS+" : "RADIUS";
    }
}
