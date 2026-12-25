/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Users → Devices (ADR 0083): devices let in by MAC, registered, renamed, blocked and deleted; apart from people. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class DevicesPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    AuditLog audit;

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract().asString();
    }

    private static io.restassured.specification.RequestSpecification post(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1));
    }

    @BeforeEach
    void reset() {
        FakeServerApi.USERS.clear();
        FakeServerApi.USER_WRITES.clear();
        FakeServerApi.USERS.put("j.meyer", new JsonObject().put("name", "j.meyer").put("fullName", "Jonas Meyer")
                .put("groups", "staff").put("password", "nt").put("disabled", false).put("replies", "")
                .put("device", false).put("logsInWith", "password").put("version", 1L));
    }

    @Test
    void aDeviceIsRegisteredInAnyNotationAndListedApartFromPeople() {
        String ada = session("ada");
        String form = get(ada, "/users/devices/new?store=staff&mac=00:1b:a9:44:20:7f");
        assertTrue(form.contains("value=\"00:1b:a9:44:20:7f\"") && form.contains("any form works"), form);
        String bad = post(ada).formParam("store", "staff").formParam("mac", "printer").when()
                .post("/users/devices/new").then().statusCode(200).extract().asString();
        assertTrue(bad.contains("a MAC address, in any notation") && bad.contains("aria-invalid=\"true\""), bad);
        post(ada).formParam("store", "staff").formParam("mac", "00-1B-A9-44-20-7F").formParam("name", "printer-2f")
                .formParam("group", "staff").when().post("/users/devices/new").then().statusCode(303)
                .header("Location", containsString("done=added&name=printer-2f"));
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.contains("\"logsInWith\":\"mac\"") && !sent.contains("generatePassword")
                && !sent.contains("passwordWorksWith"), "no password for a device: " + sent);
        assertTrue(FakeServerApi.USERS.containsKey("001ba944207f"), "kept in the store's MAC form");

        String devices = get(ada, "/users/devices?store=staff");
        assertTrue(devices.contains(">001ba944207f</a>") && devices.contains("printer-2f")
                && devices.contains("<span class=\"badge ok\">allowed</span>") && !devices.contains("j.meyer"), devices);
        assertFalse(get(ada, "/users?store=staff").contains("001ba944207f"), "not among the people");
        assertTrue(audit.recent(20).stream().anyMatch(e -> "001ba944207f".equals(e.objectId())
                && e.sentence().equals("Added device 001ba944207f (printer-2f) to store staff")
                && "device".equals(e.objectType())), "filed under the MAC as kept: " + audit.recent(3));
    }

    @Test
    void aDeviceIsRenamedBlockedAndDeletedInItsOwnWords() {
        FakeServerApi.USERS.put("001ba944207f", new JsonObject().put("name", "001ba944207f").put("fullName", "printer-2f")
                .put("groups", "staff").put("password", "none").put("disabled", false).put("replies", "")
                .put("device", true).put("logsInWith", "mac").put("version", 1L));
        String ada = session("ada");
        assertTrue(get(ada, "/users/devices?store=staff&selected=001ba944207f").contains("Block…"));
        post(ada).formParam("store", "staff").formParam("name", "printer-3f").formParam("group", "staff")
                .when().post("/users/devices/001ba944207f/edit").then().statusCode(303)
                .header("Location", containsString("done=saved&name=printer-3f"));
        assertTrue(FakeServerApi.USER_WRITES.getLast().contains("\"logsInWith\":\"mac\""), "still let in by MAC");

        String block = get(ada, "/users/001ba944207f/disable?store=staff");
        assertTrue(block.contains("Block <span class=\"mono\">001ba944207f</span>?")
                && block.contains("refused from its next MAC authentication")
                && block.contains("href=\"/users/devices?store=staff&amp;selected=001ba944207f\""), block);
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/001ba944207f/disable").then().statusCode(303)
                .header("Location", containsString("/users/devices?store=staff&selected=001ba944207f&done=device-disabled"));
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.contains("\"disabled\":\"true\"") && sent.contains("\"logsInWith\":\"mac\""), sent);
        assertTrue(get(ada, "/users/devices?store=staff&done=device-disabled&name=001ba944207f")
                .contains("Device 001ba944207f blocked"));

        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/001ba944207f/delete").then().statusCode(303)
                .header("Location", containsString("/users/devices?store=staff&done=device-deleted"));
        assertFalse(FakeServerApi.USERS.containsKey("001ba944207f"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Blocked device 001ba944207f")
                && "device".equals(e.objectType())));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted device 001ba944207f of store staff")));
        assertEquals(1, FakeServerApi.USERS.size());
    }
}
