/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.restassured.specification.RequestSpecification;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** "Confirm it's you" on the pages outside the sessions': what a wrong password was for, and that an empty one is asked for. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class ConfirmationsPageTest {

    @Inject
    AuditLog audit;

    private static final AtomicInteger NEXT = new AtomicInteger();

    /** From an address of its own each time: three wrong passwords from one make it wait. */
    private static RequestSpecification form() {
        return TestForms.form().header("X-Forwarded-For", "198.51.111." + NEXT.incrementAndGet());
    }

    private static String signedIn() {
        return form().formParam("name", "ada")
                .formParam("password", "ada").redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String post(String cookie, String path, String... form) {
        RequestSpecification f = form().cookie(SessionTokens.COOKIE, cookie);
        for (int i = 0; i < form.length; i += 2) {
            f = f.formParam(form[i], form[i + 1]);
        }
        return f.redirects().follow(false).when().post(path).then().statusCode(200).extract().asString();
    }

    private void wrongPasswordFor(String action) {
        String last = audit.recent(1).getFirst().sentence();
        assertTrue(last.startsWith("Wrong password when confirming to " + action + " ("), action + ": " + last);
    }

    @Test
    void aWrongPasswordSaysWhatItWasFor() {
        String ada = signedIn();
        for (String[] c : new String[][] {
            {"/team/otto/disable", "password", "disable otto"},
            {"/team/otto/reset-password", "password", "reset the password of otto"},
            {"/settings", "confirmPassword", "save settings that weaken the console"}
        }) {
            String page = post(ada, c[0], c[1], "wrong");
            assertTrue(page.contains("That password or code is not right."), c[0]);
            wrongPasswordFor(c[2]);
        }
        right(); // the count of wrong tries starts again: five lock her out
        ada = signedIn();
        post(ada, "/traces", "kind", "device", "name", "AABB.CCDD.EE01", "confirmPassword", "wrong");
        wrongPasswordFor("trace the logins of device aa:bb:cc:dd:ee:01");
        post(ada, "/realms/pools/vpn/leases/10.20.64.17/disconnect", "user", "d.silva", "vs", "staff-vpn",
                "confirmPassword", "wrong");
        wrongPasswordFor("disconnect d.silva on virtual server staff-vpn");
        right();
    }

    private static void right() {
        form().cookie(SessionTokens.COOKIE, signedIn()).formParam("kind", "user").formParam("name", "x")
                .formParam("confirmPassword", "ada").redirects().follow(false).when().post("/traces").then().statusCode(303);
        FakeServerApi.TRACES.clear();
    }

    /** A form sent without the password asks for it, rather than calling it wrong; nothing is counted or done. */
    @Test
    void anEmptyPasswordIsAskedForNotCalledWrong() {
        FakeServerApi.GROUPS.put("staff-old", new JsonObject().put("name", "staff-old").put("members", 0L).put("version", 1L));
        try {
            String ada = signedIn();
            long before = audit.recent(200).stream().filter(e -> e.sentence().startsWith("Wrong password")).count();
            for (int i = 0; i < 6; i++) {
                String page = post(ada, "/users/groups/staff-old/delete", "store", "staff", "confirmPassword", "");
                assertTrue(page.contains("Your password, to confirm it."), page);
                assertFalse(page.contains("is not right"), page);
            }
            assertEquals(before, audit.recent(200).stream().filter(e -> e.sentence().startsWith("Wrong password")).count());
            assertTrue(FakeServerApi.GROUPS.containsKey("staff-old"), "and nothing is deleted");
            assertTrue(signedIn() != null, "not locked out");
        } finally {
            FakeServerApi.GROUPS.remove("staff-old");
        }
    }
}
