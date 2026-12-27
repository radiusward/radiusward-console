/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Users → Import CSV: checked before writing, imported with the password, first passwords downloaded once. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class ImportPageTest {

    private static final String CSV = "name,full_name,groups,expires,logs_in_with,password_works_with\n"
            + "l.holm,\"Holm, Lars\",contractors;building,2027-03-31,,\n"
            + "r.sand,Rita Sand,staff,,certificate,\n"
            + "j.meyer,Jonas Meyer,staff,,,\n"
            + "bad name,,,,,\n";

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
    void aFileIsCheckedThenImportedAndItsPasswordsDownloadedOnce() {
        String vera = session("vera");
        given().cookie(SessionTokens.COOKIE, vera).when().get("/users/import").then().statusCode(403);
        String ada = session("ada");
        String checked = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .when().post("/users/import/check").then().statusCode(200).extract().asString();
        assertTrue(checked.contains("<b>2</b>&nbsp;rows to import") && checked.contains("1 already there")
                && checked.contains("<span class=\"badge\">already there</span> <span class=\"muted\">left as it is</span>")
                && checked.contains("group contractors does not exist: nothing comes from it")
                && checked.contains(">Import 2 users</button>") && checked.contains("1 refused")
                && checked.contains("name: letters, digits") && checked.contains("Holm, Lars")
                && checked.contains("name=\"confirmPassword\""), checked);
        assertTrue(FakeUsers.USER_WRITES.isEmpty(), "checking writes nothing");

        String wrong = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .formParam("confirmPassword", "nope").when().post("/users/import/run").then().statusCode(200)
                .extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeUsers.USER_WRITES.isEmpty());

        String done = post(ada).formParam("store", "staff").formParam("kind", "people").formParam("csv", CSV)
                .formParam("confirmPassword", "ada").when().post("/users/import/run").then().statusCode(200)
                .extract().asString();
        assertTrue(done.contains("<b>2</b> added · 1 already there, not changed · <b>1 refused</b>")
                && done.contains("<b>1 first password</b>") && done.contains("href=\"/users/import/passwords.csv\""),
                done);
        assertTrue(done.contains("already there</span> not changed"), done);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.toString().contains("import 2 users into store staff"))
                && !audit.recent(20).toString().contains("import 3 users"), audit.recent(20).toString());
        assertFalse(done.contains(FakeUsers.GENERATED), "the password is not in the page");
        assertEquals("Jonas Meyer", FakeUsers.USERS.get("j.meyer").getString("fullName"), "j.meyer not changed");
        assertTrue(FakeUsers.USER_WRITES.stream().anyMatch(w -> w.contains("\"name\":\"r.sand\"")
                && w.contains("\"logsInWith\":\"certificate\"") && !w.contains("generatePassword")));
        assertTrue(FakeUsers.USER_WRITES.stream().anyMatch(w -> w.contains("\"name\":\"l.holm\"")
                && w.contains("\"groups\":\"contractors, building\"") && w.contains("\"generatePassword\":\"true\"")));

        String file = given().cookie(SessionTokens.COOKIE, ada).when().get("/users/import/passwords.csv").then()
                .statusCode(200).header("Cache-Control", "no-store").extract().asString();
        assertEquals("name,password\r\nl.holm," + FakeUsers.GENERATED + "\r\n", file);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/users/import/passwords.csv").then().statusCode(410);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals(
                "Imported 2 users into store staff (1 already there, 1 refused)")
                && "1".equals(e.details().get("first passwords generated"))));
        assertFalse(audit.recent(20).toString().contains(FakeUsers.GENERATED), "never in the audit log");
    }

    @Test
    void aDeviceRegisteredInAnotherNotationIsAlreadyThere() {
        FakeUsers.USERS.put("001ba944207f", new io.vertx.core.json.JsonObject().put("name", "001ba944207f")
                .put("device", true).put("version", 1L));
        String checked = post(session("ada")).formParam("store", "staff").formParam("kind", "devices").formParam("csv",
                "mac,name,group\n00-1B-A9-44-20-7F,printer,\n00-1B-A9-44-20-80,other,\n").when()
                .post("/users/import/check").then().statusCode(200).extract().asString();
        assertTrue(checked.contains("1 already there") && checked.contains(">Import 1 device</button>"), checked);
    }

    @Test
    void theTemplateIsAFileTheCheckAccepts() {
        String ada = session("ada");
        for (String kind : new String[] {"people", "devices"}) {
            String csv = given().cookie(SessionTokens.COOKIE, ada).when().get("/users/import/template.csv?kind=" + kind).then()
                    .statusCode(200).header("Content-Disposition", org.hamcrest.Matchers.containsString(".csv")).extract()
                    .asString();
            assertTrue(post(ada).formParam("store", "staff").formParam("kind", kind).formParam("csv", csv).when()
                    .post("/users/import/check").then().statusCode(200).extract().asString().contains(">Import 1 "), csv);
        }
    }

    @Test
    void devicesAreImportedFromTheirOwnColumns() {
        String ada = session("ada");
        String done = post(ada).formParam("store", "staff").formParam("kind", "devices").formParam("csv",
                "mac,name,group\n00-1B-A9-44-20-7F,printer-2f,printers\n").formParam("confirmPassword", "ada").when()
                .post("/users/import/run").then().statusCode(200).extract().asString();
        assertTrue(done.contains("<b>1</b> added") && FakeUsers.USERS.containsKey("001ba944207f")
                && !done.contains("first password") && done.contains("<td class=\"mono\">00:1b:a9:44:20:7f</td>"), done);
        assertTrue(audit.recent(5).stream().anyMatch(e -> e.sentence().equals("Imported 1 device into store staff")),
                audit.recent(5).toString());
        String wrongColumns = post(ada).formParam("store", "staff").formParam("kind", "devices").formParam("csv",
                "name,full_name\nx,y\n").when().post("/users/import/check").then().statusCode(200).extract().asString();
        assertTrue(wrongColumns.contains("unknown column full_name"), wrongColumns);
    }
}
