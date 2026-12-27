/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** One field of a form as large as the pages promise; Quarkus takes 2 KB of one unless told otherwise. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class FormSizeTest {

    private static String csv(String header, int rows, String row) {
        return header + "\n" + IntStream.range(0, rows).mapToObj(row::formatted).collect(Collectors.joining("\n")) + "\n";
    }

    private static String checked(String kind, String csv) {
        return post(session("ada")).formParam("store", "staff").formParam("kind", kind).formParam("csv", csv).when()
                .post("/users/import/check").then().statusCode(200).extract().asString();
    }

    @Test
    void aThousandRowsAreReadAndMoreAreRefusedInWords() {
        assertTrue(checked("devices", csv("mac,name,group", 1000,
                "02abcd%06x,a printer with quite a long name on the second floor,staff")).contains("<b>1000</b>"));
        assertTrue(checked("people", csv("name,full_name,groups,expires,logs_in_with,password_works_with", 1000,
                "firstname.lastname%d@corp.example.org,Maximiliane Eberhardt,staff;vpn-users;contractors,2099-12-31,password,peap"))
                .contains("<b>1000</b>"));
        assertTrue(checked("people", csv("name", 1001, "user%d")).contains("1001 rows: at most 1000 an import"));
        assertTrue(checked("people", "name\n" + "x".repeat(1_100_000)).contains("At most 1 MiB a file."));
    }

    @Test
    void aCertificateChainIsTaken() {
        assertEquals(303, post(session("ada")).formParam("name", "long-chain").formParam("pem", "x".repeat(20_000))
                .formParam("key", "y".repeat(4_000)).when().post("/certs/new").statusCode());
    }
}
