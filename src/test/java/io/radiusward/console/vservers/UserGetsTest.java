/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** What a user gets, merged as the servers do it (their UserDirectory, ReplyEncoder.merge and Restrictions). */
class UserGetsTest {

    private static Users.Group group(String name, String vlan, String hours, String devices, String session,
            String pool, String onlyWhen, String replies) {
        return new Users.Group(name, vlan, hours, devices, session, pool, onlyWhen, replies, "", 1, 1);
    }

    private static UserForm user(String groups, String hours, String devices, String pool, String replies) {
        return new UserForm("u", "", groups, "password", "peap", "", false, false, "", hours, devices, pool, replies);
    }

    private static List<String> lines(UserGets g) {
        return g.lines().stream().map(l -> l.text() + (l.source().isEmpty() ? "" : " | " + l.source())).toList();
    }

    @Test
    void theFirstGroupsValueWinsButEveryonesHoursHold() {
        List<Users.Group> all = List.of(
                group("staff", "120", "Al0600-2200", "2", "28800", "vpn", "", "Filter-Id = a\nClass += x"),
                group("lab", "130", "Sa", "5", "60", "vpn6", "", "Filter-Id = b\nClass += y"));
        UserGets g = UserGets.of(user("staff, lab, gone", "Wk0800-1800", "", "", "Class = own"), all);
        assertEquals(List.of("VLAN 120 | from group staff", "Weekdays 08:00 to 18:00 | their own",
                "Every day 06:00 to 22:00 | from group staff", "Sat all day | from group lab",
                "2 devices at once | from group staff", "Address from pool vpn | from group staff",
                "Address from pool vpn6, if it gives another kind (such as IPv6) | from group lab",
                "Class = own | their own", "Logs in again after 8 h | from group staff",
                "Filter-Id = a | from group staff", "Class = x | from group staff", "Class = y | from group lab"),
                lines(g));
        assertEquals("VLAN 120", g.vlanText());
        assertEquals(List.of("gone"), g.unknownGroups());
    }

    @Test
    void theUsersOwnWinsOverItsGroups() {
        UserGets g = UserGets.of(user("staff", "", "1", "", "Tunnel-Type = VLAN\nTunnel-Private-Group-Id = \"99\""),
                List.of(group("staff", "120", "", "2", "", "", "", "")));
        assertEquals(List.of("VLAN 99 | their own", "At any hour", "1 device at once | their own"), lines(g));
    }

    @Test
    void aGroupWithConditionsNeverHidesTheNextOne() {
        Users.Group wired = group("wired", "30", "", "1", "", "", "NAS-Port-Type == Ethernet", "");
        UserGets g = UserGets.of(user("wired, staff", "", "", "", ""),
                List.of(wired, group("staff", "120", "", "2", "", "", "", "")));
        assertEquals(List.of("VLAN 30 | from group wired, only when NAS-Port-Type == Ethernet",
                "VLAN 120 | from group staff", "At any hour",
                "1 device at once | from group wired, only when NAS-Port-Type == Ethernet",
                "2 devices at once | from group staff"), lines(g));
        assertEquals("VLAN 120", g.vlanText());
        assertEquals("VLAN 30 on some logins", UserGets.of(user("wired", "", "", "", ""), List.of(wired)).vlanText());
        assertEquals("", UserGets.of(user("", "", "", "", ""), List.of()).vlanText());
    }

    @Test
    void hoursReadAsWordsOrStayAsWritten() {
        assertEquals("Weekdays 08:00 to 18:00, Sat 09:00 to 13:00", UserGets.hoursText("Wk0800-1800,Sa0900-1300"));
        assertEquals("Mon to Thu 08:00 to 17:00", UserGets.hoursText("Mo-Th0800-1700"));
        assertEquals("Mon, Wed all day", UserGets.hoursText("MoWe"));
        assertEquals("Xx0800-1800", UserGets.hoursText("Xx0800-1800"));
        assertEquals("Wk08-18", UserGets.hoursText("Wk08-18"));
    }
}
