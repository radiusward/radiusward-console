/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** What the authentication log says of devices: refused MACs per virtual server, the person a MAC is, last seen. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class DeviceLogTest {

    @Test
    void refusedMacsAreThoseOfTheStoresVirtualServersWithThePersonTheyAlsoLogInAs() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("device_log_test");
        try {
            TestDatabase.sql(db, "CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL,"
                    + " nas text NOT NULL, username text, calling_station_id text, reply text NOT NULL, reason text,"
                    + " virtual_server text NOT NULL DEFAULT 'default', nas_port_id text);"
                    + " INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, virtual_server,"
                    + " nas_port_id) VALUES"
                    // a printer refused twice on a switch of default
                    + " ('2026-12-24 10:00Z', 'access-sw-5', '000d7c2241b3', '00-0D-7C-22-41-B3', 'Access-Reject',"
                    + " 'user not in any store', 'default', 'Gi1/0/12'),"
                    + " ('2026-12-24 10:39Z', 'access-sw-5', '000d7c2241b3', '00-0D-7C-22-41-B3', 'Access-Reject',"
                    + " 'user not in any store', 'default', 'Gi1/0/12'),"
                    // a phone: refused by MAC, and logged in as j.meyer with 802.1X
                    + " ('2026-12-24 10:37Z', 'ap-hall-03', '3C:22:FB:91:0E:4A', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                    + " 'user not in any store', 'default', NULL),"
                    + " ('2026-12-24 08:00Z', 'ap-hall-03', 'j.meyer', '3c:22:fb:91:0e:4a', 'Access-Accept', NULL,"
                    + " 'default', NULL),"
                    // a guest portal's probe: another virtual server, never shown
                    + " ('2026-12-24 10:30Z', 'ap-lobby-01', 'aabbccddeeff', 'AA-BB-CC-DD-EE-FF', 'Access-Reject',"
                    + " 'user not in any store', 'harbour-guests', NULL),"
                    // a registered printer, let in
                    + " ('2026-12-24 10:40Z', 'access-sw-3', '001ba944207f', '00-1B-A9-44-20-7F', 'Access-Accept', NULL,"
                    + " 'default', 'Gi1/0/7'),"
                    + " ('2026-12-24 10:41Z', 'access-sw-3', '001ba944207f', '00-1B-A9-44-20-7F', 'Access-Reject',"
                    + " 'user not in any store', 'default', 'Gi1/0/7'),"
                    // a wrong password is no unknown device
                    + " ('2026-12-24 10:42Z', 'ap-hall-03', 'aa:bb:cc:00:11:22', NULL, 'Access-Reject', 'wrong password',"
                    + " 'default', NULL)");
            try (Connection c = db.getConnection()) {
                List<DeviceLog.Refused> refused = DeviceLog.refused(c, List.of("default"), Set.of("001ba944207f"),
                        Instant.parse("2026-12-20T00:00:00Z"), 10);
                assertEquals(List.of("000d7c2241b3", "3c22fb910e4a"), refused.stream().map(DeviceLog.Refused::mac)
                        .toList(), "newest first; the guest portal's, the registered one and a wrong password left out");
                DeviceLog.Refused printer = refused.getFirst();
                assertEquals(2, printer.times());
                assertEquals("access-sw-5", printer.nas());
                assertEquals("Gi1/0/12", printer.port());
                assertEquals("00:0d:7c:22:41:b3", printer.macText());
                assertEquals(Map.of("3c22fb910e4a", "j.meyer"), DeviceLog.people(c, List.of("000d7c2241b3",
                        "3c22fb910e4a"), Instant.parse("2026-12-01T00:00:00Z")), "the phone is j.meyer's");
                DeviceLog.Seen seen = DeviceLog.lastSeen(c, List.of("001ba944207f")).get("001ba944207f");
                assertEquals("access-sw-3", seen.nas());
                assertEquals(Instant.parse("2026-12-24T10:40:00Z"), seen.at(), "the last accept, not the reject");
                assertEquals(Map.of("00:0D:7C:22:41:B3", new DeviceLog.Seen(Instant.parse("2026-12-24T10:39:00Z"),
                        "access-sw-5", "Gi1/0/12")), DeviceLog.lastRefused(c, List.of("default"),
                        List.of("00:0D:7C:22:41:B3", "aabbccddeeff", "aabbcc001122"), Instant.parse("2026-12-20T00:00:00Z")),
                        "the latest, by the name as stored; not a guest portal's, nor a wrong password");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA IF EXISTS device_log_test CASCADE");
        }
    }
}
