/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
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

/** Users → Import CSV: checked before writing, imported with the password, first passwords downloaded once. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class ImportPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static final String CSV = "name,full_name,groups,expires,logs_in_with,password_works_with\n"
            + "l.holm,\"Holm, Lars\",contractors;building,2027-03-31,,\n"
            + "r.sand,Rita Sand,staff,,certificate,\n"
            + "j.meyer,Jonas Meyer,staff,,,\n"
            + "bad name,,,,,\n";

    @Inject
    AuditLog audit;

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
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
    void aFileIsCheckedThenImportedAndItsPasswordsDownloadedOnce() {
        String vera = session("vera");
        given().cookie(SessionTokens.COOKIE, vera).when().get("/users/import").then().statusCode(403);
        String ada = session("ada");
        String checked = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .when().post("/users/import/check").then().statusCode(200).extract().asString();
        assertTrue(checked.contains("<b>3</b>&nbsp;rows to import") && checked.contains("1 refused")
                && checked.contains("name: letters, digits") && checked.contains("Holm, Lars")
                && checked.contains("name=\"confirmPassword\""), checked);
        assertTrue(FakeServerApi.USER_WRITES.isEmpty(), "checking writes nothing");

        String wrong = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .formParam("confirmPassword", "nope").when().post("/users/import/run").then().statusCode(200)
                .extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.USER_WRITES.isEmpty());

        String done = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .formParam("confirmPassword", "ada").when().post("/users/import/run").then().statusCode(200)
                .extract().asString();
        assertTrue(done.contains("<b>2</b> added · 1 already there, not changed · <b>1 refused</b>")
                && done.contains("<b>1 first password</b>") && done.contains("href=\"/users/import/passwords.csv\""),
                done);
        assertFalse(done.contains(FakeServerApi.GENERATED), "the password is not in the page");
        assertEquals("Jonas Meyer", FakeServerApi.USERS.get("j.meyer").getString("fullName"), "j.meyer not changed");
        assertTrue(FakeServerApi.USER_WRITES.stream().anyMatch(w -> w.contains("\"name\":\"r.sand\"")
                && w.contains("\"logsInWith\":\"certificate\"") && !w.contains("generatePassword")));
        assertTrue(FakeServerApi.USER_WRITES.stream().anyMatch(w -> w.contains("\"name\":\"l.holm\"")
                && w.contains("\"groups\":\"contractors, building\"") && w.contains("\"generatePassword\":\"true\"")));

        String file = given().cookie(SessionTokens.COOKIE, ada).when().get("/users/import/passwords.csv").then()
                .statusCode(200).header("Cache-Control", "no-store").extract().asString();
        assertEquals("name,password\r\nl.holm," + FakeServerApi.GENERATED + "\r\n", file);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/users/import/passwords.csv").then().statusCode(410);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals(
                "Imported 2 users into store staff (1 already there, 1 refused)")
                && "1".equals(e.details().get("first passwords generated"))));
        assertFalse(audit.recent(20).toString().contains(FakeServerApi.GENERATED), "never in the audit log");
    }

    @Test
    void devicesAreImportedFromTheirOwnColumns() {
        String ada = session("ada");
        String done = post(ada).formParam("store", "staff").formParam("kind", "devices").formParam("csv",
                "mac,name,group\n00-1B-A9-44-20-7F,printer-2f,printers\n").formParam("confirmPassword", "ada").when()
                .post("/users/import/run").then().statusCode(200).extract().asString();
        assertTrue(done.contains("<b>1</b> added") && FakeServerApi.USERS.containsKey("001ba944207f")
                && !done.contains("first password"), done);
        String wrongColumns = post(ada).formParam("store", "staff").formParam("kind", "devices").formParam("csv",
                "name,full_name\nx,y\n").when().post("/users/import/check").then().statusCode(200).extract().asString();
        assertTrue(wrongColumns.contains("unknown column full_name"), wrongColumns);
    }
}
