/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Import CSV: read as RFC 4180 has it, each row checked as Add user and Add device would take it. */
class UserImportTest {

    @Test
    void quotedFieldsKeepCommasQuotesAndLineBreaks() {
        Csv.Read r = Csv.read("﻿name,full_name\r\nl.holm,\"Holm, Lars \"\"LH\"\"\"\r\n\r\nr.sand,\"Rita\nSand\"\n");
        assertNull(r.problem());
        assertEquals(List.of("name", "full_name"), r.header(), "the byte order mark skipped");
        assertEquals(2, r.rows().size(), "an empty line is no row");
        assertEquals("Holm, Lars \"LH\"", r.rows().getFirst().fields().get("full_name"));
        assertEquals("Rita\nSand", r.rows().get(1).fields().get("full_name"));
        assertEquals(4, r.rows().get(1).line(), "the line it starts on");
        assertTrue(Csv.read("name\n\"open").problem().contains("never closed"));
        assertTrue(Csv.read("name\na,b").problem().contains("line 2 has 2 fields, the header 1"));
    }

    @Test
    void peopleRowsAreCheckedEachWithItsProblem() {
        UserImport.Checked c = UserImport.check("name,full_name,groups,expires,logs_in_with,password_works_with\n"
                + "l.holm,Lars Holm,contractors;building,2027-03-31,password,peap\n"
                + "r.sand,Rita Sand,staff,,certificate,\n"
                + "bad name,,,,,\n"
                + "l.holm,again,,,,\n"
                + "aabbccddeeff,a device,,,,\n"
                + "x.y,,,31 Mar 2027,,\n"
                + "z.w,,,,sms,\n", false);
        assertNull(c.problem());
        assertEquals(2, c.good());
        assertEquals("contractors, building", c.rows().getFirst().form().groups(), "; or , between groups");
        assertEquals("certificate", c.rows().get(1).form().logsInWith());
        assertEquals(List.of("name: letters, digits and . _ @ : + -", "name: twice in the file",
                "name: a MAC address — devices are imported on the Devices tab", "expires: a day as 2027-03-31",
                "logs_in_with: password or certificate"), c.rows().stream().filter(r -> !r.ok())
                .map(UserImport.Row::problem).toList());
        assertTrue(UserImport.check("name,password\nx,secret\n", false).problem().contains("unknown column password"),
                "a password column is refused: the servers generate them");
        assertTrue(UserImport.check("full_name\nx\n", false).problem().contains("no name column"));
    }

    @Test
    void oneThatExpiredAndADeviceOfTwoGroupsAreSaid() {
        UserImport.Checked c = UserImport.against(UserImport.check("name,expires\nl.holm,2020-01-01\nr.sand,2099-01-01\n", false),
                java.util.Set.of(), List.of());
        assertTrue(c.rows().getFirst().ok(), "imported all the same");
        assertEquals("already expired: refused at every login", c.rows().getFirst().warning());
        assertNull(c.rows().get(1).warning());
        assertEquals("group: one group for a device", UserImport.check("mac,group\n001ba944207f,\"printers,cameras\"\n", true)
                .rows().getFirst().problem());
    }

    @Test
    void devicesTakeAnyNotationOnceEach() {
        UserImport.Checked c = UserImport.check("mac,name,group\n00-1B-A9-44-20-7F,printer-2f,printers\n"
                + "001b.a944.207f,again,printers\nnot-a-mac,x,\n", true);
        assertEquals(1, c.good());
        assertEquals("mac", c.rows().getFirst().form().logsInWith());
        assertEquals(List.of("mac: twice in the file", "mac: a MAC address, in any notation"), c.rows().stream()
                .filter(r -> !r.ok()).map(UserImport.Row::problem).toList());
    }

    @Test
    void everythingWrongWithARowIsSaidAtOnce() {
        UserImport.Row r = UserImport.check("name,groups,expires,logs_in_with,password_works_with\n"
                + "l.holm,_x,2027-02-31,token,md5\n", false).rows().getFirst();
        org.junit.jupiter.api.Assertions.assertEquals("groups: _x: letters, digits and . _ -; expires: a day as 2027-03-31;"
                + " logs_in_with: password or certificate; password_works_with: peap (NT hash) or pap (bcrypt)", r.problem());
    }
}
