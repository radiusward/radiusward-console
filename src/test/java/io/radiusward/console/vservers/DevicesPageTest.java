/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditLog;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Users → Devices (ADR 0083): devices let in by MAC, registered, renamed, blocked and deleted; apart from people. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class DevicesPageTest {

    @Inject
    AuditLog audit;

    @BeforeEach
    void reset() {
        FakeUsers.USERS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.USERS.put("j.meyer", new JsonObject().put("name", "j.meyer").put("fullName", "Jonas Meyer")
                .put("groups", "staff").put("password", "nt").put("disabled", false).put("replies", "")
                .put("device", false).put("logsInWith", "password").put("version", 1L));
    }

    @Test
    void aDeviceIsRegisteredInAnyNotationAndListedApartFromPeople() {
        String ada = session("ada");
        String form = get(ada, "/users/devices/new?store=staff&mac=00:1b:a9:44:20:7f");
        assertTrue(form.contains("value=\"00:1b:a9:44:20:7f\"") && form.contains("any form works"), form);
        String bad = post(ada).formParam("store", "staff").formParam("mac", "printer").formParam("confirmPassword", "ada").when()
                .post("/users/devices/new").then().statusCode(200).extract().asString();
        assertTrue(bad.contains("a MAC address, in any notation") && bad.contains("aria-invalid=\"true\""), bad);
        post(ada).formParam("store", "staff").formParam("mac", "00-1B-A9-44-20-7F").formParam("name", "printer-2f")
                .formParam("group", "staff").formParam("confirmPassword", "ada").when().post("/users/devices/new").then().statusCode(303)
                .header("Location", containsString("done=added&name=printer-2f"));
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.contains("\"logsInWith\":\"mac\"") && !sent.contains("generatePassword")
                && !sent.contains("passwordWorksWith"), "no password for a device: " + sent);
        assertTrue(FakeUsers.USERS.containsKey("001ba944207f"), "kept in the store's MAC form");

        String devices = get(ada, "/users/devices?store=staff");
        assertTrue(devices.contains(">00:1b:a9:44:20:7f</a>") && devices.contains("printer-2f")
                && devices.contains("<span class=\"badge ok\">allowed</span>") && !devices.contains("j.meyer"), devices);
        assertFalse(get(ada, "/users?store=staff").contains("00:1b:a9:44:20:7f"), "not among the people");
        assertTrue(audit.recent(20).stream().anyMatch(e -> "001ba944207f".equals(e.objectId())
                && e.sentence().equals("Added device 001ba944207f (printer-2f) to store staff")
                && "device".equals(e.objectType())), "filed under the MAC as kept: " + audit.recent(3));
    }

    @Test
    void aDeviceIsRenamedBlockedAndDeletedInItsOwnWords() {
        FakeUsers.USERS.put("001ba944207f", new JsonObject().put("name", "001ba944207f").put("fullName", "printer-2f")
                .put("groups", "staff").put("password", "none").put("disabled", false).put("replies", "")
                .put("device", true).put("logsInWith", "mac").put("version", 1L));
        String ada = session("ada");
        FakeUsers.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120").put("members", 1L)
                .put("version", 1L));
        String panel = get(ada, "/users/devices?store=staff&selected=001ba944207f");
        assertTrue(panel.contains("Block…") && panel.contains("What this device gets")
                && panel.contains("VLAN 120 <span class=\"muted\">from group staff</span>"), panel);
        post(ada).formParam("store", "staff").formParam("name", "printer-3f").formParam("group", "staff")
                .when().post("/users/devices/001ba944207f/edit").then().statusCode(303)
                .header("Location", containsString("done=saved&name=printer-3f"));
        assertTrue(FakeUsers.USER_WRITES.getLast().contains("\"logsInWith\":\"mac\""), "still let in by MAC");
        assertTrue(audit.recent(20).stream().anyMatch(e -> "printer-2f → printer-3f".equals(e.details().get("name"))),
                "a device has a name, not a full name");

        String block = get(ada, "/users/001ba944207f/disable?store=staff");
        assertTrue(block.contains("Block <span class=\"mono\">00:1b:a9:44:20:7f</span>?")
                && block.contains("refused from its next MAC authentication")
                && block.contains("href=\"/users/devices?store=staff&amp;selected=001ba944207f\""), block);
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/001ba944207f/disable").then().statusCode(303)
                .header("Location", containsString("/users/devices?store=staff&selected=001ba944207f&done=device-disabled"));
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.contains("\"disabled\":\"true\"") && sent.contains("\"logsInWith\":\"mac\""), sent);
        assertTrue(get(ada, "/users/devices?store=staff&done=device-disabled&name=001ba944207f")
                .contains("Device 00:1b:a9:44:20:7f blocked"));

        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/001ba944207f/delete").then().statusCode(303)
                .header("Location", containsString("/users/devices?store=staff&done=device-deleted"));
        assertFalse(FakeUsers.USERS.containsKey("001ba944207f"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Blocked device 001ba944207f")
                && "device".equals(e.objectType())));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted device 001ba944207f of store staff")));
        assertEquals(1, FakeUsers.USERS.size());
    }

    @Test
    void addingADeviceOrChangingItsGroupAsksForThePassword() {
        String ada = session("ada");
        String asked = post(ada).formParam("store", "staff").formParam("mac", "00-1B-A9-44-20-90").formParam("name", "cam")
                .when().post("/users/devices/new").then().statusCode(200).extract().asString();
        assertTrue(asked.contains("Your password, to confirm it.</span>") && asked.contains("value=\"cam\"")
                && FakeUsers.USER_WRITES.isEmpty(), asked);
        FakeUsers.USERS.put("001ba9442091", new JsonObject().put("name", "001ba9442091").put("fullName", "cam")
                .put("groups", "").put("password", "none").put("device", true).put("logsInWith", "mac").put("version", 1L));
        FakeUsers.USERS.put("001ba9442092", new JsonObject().put("name", "001ba9442092").put("groups", "cameras")
                .put("password", "none").put("device", true).put("logsInWith", "mac").put("version", 1L));
        String group = post(ada).formParam("store", "staff").formParam("name", "cam-2").formParam("group", "cameras").when()
                .post("/users/devices/001ba9442091/edit").then().statusCode(200).extract().asString();
        assertTrue(group.contains("Your password, to confirm it.") && group.contains("value=\"cam-2\"")
                && group.contains("<option value=\"cameras\" selected>") && group.contains("data-asked-by=\"group\"><div")
                && FakeUsers.USER_WRITES.isEmpty(), group);
        post(ada).formParam("store", "staff").formParam("name", "cam-2").formParam("group", "").when()
                .post("/users/devices/001ba9442091/edit").then().statusCode(303).header("Location", containsString("done=saved"));
        post(ada).formParam("store", "staff").formParam("name", "cam-2").formParam("group", "cameras")
                .formParam("confirmPassword", "ada").when().post("/users/devices/001ba9442091/edit").then().statusCode(303)
                .header("Location", containsString("done=saved"));
        assertEquals("cameras", FakeUsers.USERS.get("001ba9442091").getString("groups"));
        assertFalse(get(ada, "/users/devices/new").contains("confirmPassword")
                || get(ada, "/users/devices?selected=001ba9442091").contains("confirmPassword"), "typed a moment ago");
    }

    @Test
    void aLongListIsReadInPagesAndGoesBackToThePageItCameFrom() {
        for (int i = 0; i < 120; i++) {
            String mac = "0000dd0000%02x".formatted(i);
            FakeUsers.USERS.put(mac, new JsonObject().put("name", mac).put("groups", "").put("password", "none")
                    .put("device", true).put("logsInWith", "mac").put("version", 1L));
        }
        String ada = session("ada");
        String first = get(ada, "/users/devices?store=staff");
        assertTrue(first.contains("1–50 of 120 devices") && first.contains("&amp;after=0000dd000031\">Next →</a>")
                && !first.contains("← First") && !first.contains("← Previous") && !first.contains(">00:00:dd:00:00:32</a>"), first);
        String second = get(ada, "/users/devices?store=staff&after=0000dd000031");
        assertTrue(second.contains(">00:00:dd:00:00:32</a>") && second.contains("51–100 of 120 devices")
                && second.contains("href=\"/users/devices?store=staff\">← Previous</a>") && second.contains("Next →")
                && second.contains("name=\"after\" value=\"0000dd000031\"")
                && second.contains("store=staff&amp;after=0000dd000031&amp;selected=0000dd000032"), second);
        String last = get(ada, "/users/devices?store=staff&after=0000dd000063");
        assertTrue(last.contains("101–120 of 120 devices") && !last.contains("Next →") && last.contains("← First")
                && last.contains("&amp;after=0000dd000031\">← Previous</a>"), last);
        String gone = get(ada, "/users/devices?store=staff&after=0000dd000031x");
        assertTrue(gone.contains("50 of 120 devices") && !gone.contains("–") && gone.contains("← First")
                && !gone.contains("← Previous"), "started after one deleted meanwhile: no numbers made up");
        assertTrue(get(ada, "/users/devices?store=staff&after=0000dd000077").contains("No device after this one."));
        assertTrue(get(ada, "/users/devices?store=staff&q=0000dd").contains("store=staff&amp;q=0000dd&amp;after=0000dd000031\">Next"),
                "the search goes along");
        String panel = get(ada, "/users/devices?store=staff&after=0000dd000031&selected=0000dd000033");
        String back = "&back=%26after%3D0000dd000031";
        assertTrue(panel.contains("/disable?store=staff" + back.replace("&", "&amp;")) || panel.contains("/disable?store=staff"
                + back), panel);
        post(ada).formParam("store", "staff").formParam("name", "cam").formParam("group", "").formParam("back",
                "&after=0000dd000031").when().post("/users/devices/0000dd000033/edit").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("&done=saved&name=cam&after=0000dd000031"));
        String asked = post(ada).formParam("store", "staff").formParam("name", "cam").formParam("group", "staff").formParam("back",
                "&after=0000dd000031").when().post("/users/devices/0000dd000033/edit").then().statusCode(200).extract().asString();
        assertTrue(asked.contains("51–100 of 120 devices") && asked.contains("Your password"), "the page stays while it asks");
        String block = io.restassured.RestAssured.given().urlEncodingEnabled(false).cookie(io.radiusward.console.session.SessionTokens.COOKIE, ada).when()
                    .get("/users/0000dd000033/disable?store=staff" + back).then().statusCode(200).extract().asString();
        assertTrue(block.contains("store=staff&amp;after=0000dd000031&amp;selected=0000dd000033"), block);
        post(ada).formParam("store", "staff").formParam("back", "&after=0000dd000031").formParam("confirmPassword", "ada").when()
                .post("/users/0000dd000033/delete").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("&after=0000dd000031"));
        String form = post(ada).formParam("store", "staff").formParam("name", "0000dd000032").formParam("after", "0000dd000031")
                .when().post("/devices-selected/block").then().statusCode(200).extract().asString();
        assertTrue(form.contains("href=\"/users/devices?store=staff&amp;after=0000dd000031\""), form);
    }
}
