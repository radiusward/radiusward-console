/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.restassured.specification.RequestSpecification;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Several devices registered, moved to a group, blocked or deleted at once. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SelectedDevicesPageTest {

    private static final String ONE = "001ba9442101";
    private static final String TWO = "001ba9442102";
    private static final String OTHER = "001ba9442103";

    @Inject
    AuditLog audit;

    @BeforeEach
    void three() {
        FakeUsers.USERS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.GROUPS.clear();
        for (String mac : new String[] {ONE, TWO, OTHER}) {
            FakeUsers.USERS.put(mac, new JsonObject().put("name", mac).put("fullName", "").put("groups", "printers")
                    .put("password", "none").put("disabled", false).put("replies", "").put("device", true)
                    .put("logsInWith", "mac").put("version", 1L));
        }
        FakeUsers.USERS.put("c.novak", new JsonObject().put("name", "c.novak").put("groups", "printers").put("password", "nt")
                .put("disabled", false).put("replies", "").put("device", false).put("version", 1L));
        for (String g : new String[] {"printers", "cameras"}) {
            FakeUsers.GROUPS.put(g, new JsonObject().put("name", g).put("vlan", "140").put("version", 1L));
        }
    }

    /** Two devices, a person and one that is gone: only the two are acted on. */
    private static RequestSpecification two(String as) {
        return post(as).formParam("store", "staff").formParam("name", ONE, TWO, "c.novak", "001ba94421ff");
    }

    private static String sent(RequestSpecification form, String to) {
        return form.when().post("/devices-selected/" + to).then().statusCode(200).extract().asString();
    }

    private AuditEntry last(String mac) {
        return audit.recent(40).stream().filter(e -> mac.equals(e.objectId())).findFirst().orElseThrow();
    }

    @Test
    void refusedMacsAreRegisteredIntoOneGroupEachWithItsNameAndAuditEntry() {
        String ada = session("ada");
        String form = sent(post(ada).formParam("store", "staff").formParam("name", "00:0d:7c:22:41:b3", "00:0d:7c:22:41:b4",
                "000D7C2241B3", "printer"), "register");
        assertTrue(form.contains("2 devices selected") && form.contains("aria-label=\"Name of 00:0d:7c:22:41:b4\"")
                && form.contains("name=\"confirmPassword\""), "each MAC once: " + form);
        String wrong = sent(post(ada).formParam("store", "staff").formParam("name", "00:0d:7c:22:41:b3", "00:1b:a9:44:21:01")
                .formParam("label", "printer-2f", "").formParam("group", "cameras").formParam("confirmPassword", "nope"),
                "register/run");
        assertTrue(wrong.contains("That password or code is not right.") && wrong.contains("value=\"printer-2f\"")
                && wrong.contains("<option value=\"cameras\" selected>") && FakeUsers.USER_WRITES.isEmpty(), wrong);
        assertTrue(sent(post(ada).formParam("store", "staff").formParam("name", "00:0d:7c:22:41:b3").formParam("group", "nope")
                .formParam("confirmPassword", "ada"), "register/run").contains("Choose a group."));

        String done = sent(post(ada).formParam("store", "staff").formParam("name", "00:0d:7c:22:41:b3", "00:1b:a9:44:21:01",
                "00:0d:7c:22:41:b4").formParam("label", "printer-2f", "", "printer-3f").formParam("group", "cameras")
                .formParam("confirmPassword", "ada"), "register/run");
        assertTrue(done.contains("<b>2</b> registered in group cameras") && done.contains("<b>1 refused</b>")
                && done.contains("exists already"), "one refused leaves the others registered: " + done);
        assertTrue(done.contains(">00:0d:7c:22:41:b3</a>") && done.contains("selected=000d7c2241b3\""), "as the list shows it");
        assertTrue(form.contains(">cameras · VLAN 140</option>"), "what the group gives: " + form);
        assertEquals("printer-2f", FakeUsers.USERS.get("000d7c2241b3").getString("fullName"));
        assertEquals("printer-3f", FakeUsers.USERS.get("000d7c2241b4").getString("fullName"), "the name typed beside it");
        assertEquals("cameras", FakeUsers.USERS.get("000d7c2241b4").getString("groups"));
        assertEquals("Added device 000d7c2241b3 (printer-2f) to store staff", last("000d7c2241b3").sentence());
    }

    @Test
    void afterServersThatDoNotAnswerTheOthersAreNotTriedAndARefusalStopsNoOne() {
        String ada = session("ada");
        RequestSpecification all = post(ada).formParam("store", "staff").formParam("name", ONE, TWO, OTHER)
                .formParam("confirmPassword", "ada");
        try {
            FakeUsers.REFUSED.set(ONE);
            String refused = sent(all, "block/run");
            assertTrue(refused.contains("<b>2</b> blocked") && refused.contains("<b>1 refused</b>")
                    && refused.contains("refused by the store"), refused);
            FakeUsers.REFUSED.set(null);
            FakeUsers.SILENT.set(TWO);
            String silent = sent(post(ada).formParam("store", "staff").formParam("name", ONE, TWO, OTHER)
                    .formParam("confirmPassword", "ada"), "delete/run");
            assertTrue(silent.contains("<b>1</b> deleted") && silent.contains("<b>2 refused</b>")
                    && silent.contains("does not answer") && silent.contains("Not tried:"), silent);
            assertTrue(!FakeUsers.USERS.containsKey(ONE) && FakeUsers.USERS.containsKey(OTHER), "the last is left as it was");
        } finally {
            FakeUsers.REFUSED.set(null);
            FakeUsers.SILENT.set(null);
        }
    }

    @Test
    void theirGroupIsReplacedAndAPersonIsNeverTouched() {
        FakeUsers.USERS.get(TWO).put("groups", "cameras");
        String ada = session("ada");
        String form = sent(two(ada), "group");
        assertTrue(form.contains("2 devices selected") && !form.contains("value=\"c.novak\"")
                && form.contains("Left out, not in the store any more: c.novak, 00:1b:a9:44:21:ff."), form);
        assertTrue(sent(two(ada).formParam("group", "").formParam("confirmPassword", "ada"), "group/run")
                .contains("Choose a group.") && FakeUsers.USER_WRITES.isEmpty());
        String done = sent(two(ada).formParam("group", "cameras").formParam("confirmPassword", "ada"), "group/run");
        assertTrue(done.contains("<b>1</b> moved to group cameras") && done.contains("1 not changed")
                && done.contains("already in it"), done);
        assertEquals("cameras", FakeUsers.USERS.get(ONE).getString("groups"));
        assertEquals("printers", FakeUsers.USERS.get(OTHER).getString("groups"), "not selected");
        assertEquals("printers", FakeUsers.USERS.get("c.novak").getString("groups"));
        assertTrue(FakeUsers.USER_WRITES.getLast().contains("\"logsInWith\":\"mac\""), "still let in by MAC");
        assertEquals("printers → cameras", last(ONE).details().get("groups"));

        String none = sent(two(ada).formParam("group", ",").formParam("confirmPassword", "ada"), "group/run");
        assertTrue(none.contains("<b>2</b> taken out of their group"), none);
        assertEquals("", FakeUsers.USERS.get(ONE).getString("groups"));
        assertTrue(sent(two(ada).formParam("group", ",").formParam("confirmPassword", "ada"), "group/run")
                .contains("in no group already"));
    }

    @Test
    void blockingAndDeletingAskForThePasswordEveryTime() {
        String ada = session("ada");
        sent(two(ada).formParam("group", "cameras").formParam("confirmPassword", "ada"), "group/run");
        FakeUsers.USER_WRITES.clear();
        for (String action : new String[] {"block", "delete"}) {
            String form = sent(two(ada), action);
            assertTrue(form.contains("name=\"confirmPassword\"") && form.contains("name=\"disconnect\">"),
                    "asked though typed a moment ago, and disconnecting is unticked: " + form);
            sent(two(ada), action + "/run");
        }
        assertTrue(FakeUsers.USER_WRITES.isEmpty() && FakeUsers.USERS.size() == 4, "nothing without it");

        String blocked = sent(two(ada).formParam("confirmPassword", "ada"), "block/run");
        assertTrue(blocked.contains("<b>2</b> blocked") && !blocked.contains("Its sessions"), blocked);
        assertEquals("Blocked device " + ONE, last(ONE).sentence());
        assertEquals(AuditEntry.Kind.SECURITY, last(ONE).kind());
        assertTrue(sent(two(ada).formParam("confirmPassword", "ada"), "block/run").contains("blocked already"));

        assertFalse(sent(two(ada), "unblock").contains("name=\"disconnect\""), "nothing to disconnect");
        sent(two(ada), "unblock/run");
        assertTrue(FakeUsers.USERS.get(ONE).getBoolean("disabled"), "not without the password");
        FakeUsers.USERS.get(TWO).put("disabled", false);
        String unblocked = sent(two(ada).formParam("disconnect", "on").formParam("confirmPassword", "ada"), "unblock/run");
        assertTrue(unblocked.contains("<b>1</b> unblocked") && unblocked.contains("was not blocked")
                && !unblocked.contains("Its sessions"), unblocked);
        assertFalse(FakeUsers.USERS.get(ONE).getBoolean("disabled"));
        assertEquals("cameras", FakeUsers.USERS.get(ONE).getString("groups"), "its group kept");
        assertEquals("Unblocked device " + ONE, last(ONE).sentence());

        String deleted = sent(two(ada).formParam("disconnect", "on").formParam("confirmPassword", "ada"), "delete/run");
        assertTrue(deleted.contains("<b>2</b> deleted") && deleted.contains("Its sessions: none was open.")
                && !deleted.contains("selected=" + ONE), deleted);
        assertEquals(java.util.Set.of(OTHER, "c.novak"), java.util.Set.copyOf(FakeUsers.USERS.keySet()));
        assertEquals("Deleted device " + TWO + " of store staff", last(TWO).sentence());
    }

    @Test
    void fiftyAreRegisteredInOneGo() {
        String[] macs = java.util.stream.IntStream.range(0, 50).mapToObj("00:00:cc:00:00:%02x"::formatted).toArray(String[]::new);
        String done = sent(post(session("ada")).formParam("store", "staff").formParam("name", (Object[]) macs)
                .formParam("group", "cameras").formParam("confirmPassword", "ada"), "register/run");
        assertTrue(done.contains("<b>50</b> registered in group cameras") && !done.contains("refused"), done);
        assertEquals(54, FakeUsers.USERS.size());
    }

    @Test
    void onlyAdminsSelectAndTheyGoBackToTheSearch() {
        String ada = session("ada");
        String list = get(ada, "/users/devices?store=staff&q=001ba9442");
        assertTrue(list.contains("data-picks") && list.contains("name=\"keep\" value=\"&amp;q=001ba9442\""), list);
        assertFalse(get(session("vera"), "/users/devices").contains("data-picks"));
        two(session("vera")).when().post("/devices-selected/delete/run").then().statusCode(403);
        String form = sent(two(ada).formParam("keep", "&q=001ba9442"), "block");
        assertEquals(3, form.split("href=\"/users/devices\\?store=staff&amp;q=001ba9442\"", -1).length, "both Cancels: " + form);
        assertFalse(sent(two(ada).formParam("keep", "&done=device-deleted&name=x"), "block").contains("device-deleted"));
        assertTrue(sent(post(ada).formParam("store", "staff"), "delete/run").contains("No device is selected."));
    }
}
