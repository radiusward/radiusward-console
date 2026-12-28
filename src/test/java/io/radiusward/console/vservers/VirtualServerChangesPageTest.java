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
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Changing a virtual server away from the usual path: nothing changed, changed by another, refused field by field. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class VirtualServerChangesPageTest {

    @Inject
    AuditLog audit;

    @BeforeEach
    void fixture() {
        FakeVirtualServers.put("dell", Map.of("accounting.port", "23401", "auth.port", "23400", "catch-all.address",
                "198.51.100.80/28", "auth.stores", "users", "auth.store.users.type", "file", "auth.store.users.path",
                "/etc/users", "auth.eap.methods", "md5", "auth.totp.mode", "challenge", "auth.totp.digits", "6",
                "auth.reject.delay", "1s"));
    }

    @AfterEach
    void mended() {
        FakeServerApi.BROKEN.clear();
        FakeServerApi.TRACES.clear();
        FakeVirtualServers.ROWS.remove("dell");
        FakeVirtualServers.ROWS.remove("glen");
    }

    private static String text(String html) {
        return html.replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&");
    }

    private static Map<String, String> auth(String version) {
        return new HashMap<>(Map.of("version", version, "settings", "own", "store0.name", "users", "store0.type", "file",
                "store0.path", "/etc/users", "eap.md5", "on", "totpMode", "challenge", "totpDigits", "6", "rejectDelay",
                "1s"));
    }

    private static String version() {
        return Long.toString(FakeVirtualServers.ROWS.get("dell").version());
    }

    private static String save(String ada, Map<String, String> form) {
        return text(post(ada).formParams(form).when().post("/vservers/dell/auth/edit").then().statusCode(200).extract()
                .asString());
    }

    @Test
    void theLoginFormSavesOnlyWhatChangedAndNeverOverAnother() {
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        post(ada).formParams(auth(version())).when().post("/vservers/dell/auth/edit").then().statusCode(303)
                .header("Location", containsString("done=unchanged"));

        Map<String, String> more = auth(version());
        more.put("action", "add");
        String added = save(ada, more);
        assertTrue(added.contains("name=\"store1.type\"") && added.contains("value=\"/etc/users\""), "one more row: " + added);

        Map<String, String> stale = auth("0");
        stale.put("rejectDelay", "2s");
        String conflict = save(ada, stale);
        assertTrue(conflict.contains("Someone changed dell while you were editing it"), conflict);
        assertEquals(writes, FakeVirtualServers.WRITES.size(), "none of them wrote anything");
    }

    @Test
    void theServersRefusalsAreShownAtTheirFields() {
        String ada = session("ada");
        Map<String, String> form = auth(version());
        form.putAll(Map.of("store0.type", "ldap", "store0.url", "ldaps://dc1", "store0.baseDn", "DC=corp", "store0.bindDn",
                "CN=svc", "store0.password", "pw", "confirmPassword", "ada"));
        List<String> settings = List.of("auth.store.users.bind.dn", "auth.store.users.base.dn",
                "auth.store.users.user.filter", "secrets.auth.store.users.bind.password", "auth.store.users.url",
                "auth.eap.tls.ca", "auth.eap.tls.certificate", "auth.eap.methods", "auth.stores", "odd.one");
        StringBuilder all = new StringBuilder("422 [");
        for (int i = 0; i < settings.size(); i++) {
            all.append(i == 0 ? "" : ",").append("{\"field\":\"").append(settings.get(i)).append("\",\"message\":\"refused-")
                    .append(i).append("-\"}");
        }
        FakeServerApi.BROKEN.put("PUT /virtual-servers/dell", all + "]");
        String page = save(ada, form);
        for (int i = 0; i < settings.size(); i++) {
            assertTrue(page.contains("refused-" + i + "-"), settings.get(i) + " said somewhere: " + page);
        }
        assertFalse(page.contains("value=\"pw\""), "the password is not sent back");
    }

    @Test
    void aLoginTestAndAStoreCheckNeedSomethingToTry() {
        String ada = session("ada");
        int tests = FakeVirtualServers.LOGIN_TESTS.size();
        String nobody = text(post(ada).formParam("user", " ").when().post("/vservers/dell/login-test").then().statusCode(200)
                .extract().asString());
        assertTrue(nobody.contains("Enter a user name.") && FakeVirtualServers.LOGIN_TESTS.size() == tests, nobody);
        post(ada).formParam("user", "bob").formParam("called", "x").formParam("calledStationId", "AP:guest")
                .formParam("callingStationId", " 02-AB-CD-00-12-31 ").when().post("/vservers/dell/login-test").then()
                .statusCode(200);
        assertTrue(FakeVirtualServers.LOGIN_TESTS.getLast().contains("\"Calling-Station-Id\":\"02-AB-CD-00-12-31\"")
                && FakeVirtualServers.LOGIN_TESTS.getLast().contains("\"Called-Station-Id\":\"AP:guest\""),
                FakeVirtualServers.LOGIN_TESTS.getLast());

        int checks = FakeVirtualServers.STORE_CHECKS.size();
        for (String index : List.of("-1", "7", "1")) {
            Map<String, String> form = auth(version());
            form.put("store1.type", "file"); // an empty row
            assertTrue(post(ada).formParams(form).when().post("/vservers/dell/auth/store-check?store=" + index).then()
                    .statusCode(200).extract().asString().contains("Fill in the store first."), index);
        }
        Map<String, String> noPath = auth(version());
        noPath.put("store0.path", "");
        assertTrue(post(ada).formParams(noPath).when().post("/vservers/dell/auth/store-check?store=0").then().statusCode(200)
                .extract().asString().contains("Not checked: required"));
        assertEquals(checks, FakeVirtualServers.STORE_CHECKS.size(), "the servers were not asked");
        FakeServerApi.BROKEN.put("POST /virtual-servers/dell/store-check",
                "200 {\"ok\":false,\"message\":\"not reached: refused\"}");
        String part = post(ada).formParams(auth(version())).when().post("/vservers/dell/auth/store-check?store=0").then()
                .statusCode(200).extract().asString();
        assertEquals(1, part.split("not reached", -1).length - 1, "said once: " + part);
    }

    @Test
    void aVirtualServerOfEveryTransportIsDescribedByItsPorts() {
        String ada = session("ada");
        FakeServerApi.BROKEN.put("GET /virtual-servers", "200 {\"transports\":{\"auth\":true,\"radsec\":true,\"dtls\":true,"
                + "\"tcp\":true,\"tacacs\":true},\"virtualServers\":[]}");
        post(ada).formParams(Map.of("name", "glen", "nasMode", "individual", "radsec", "on", "radsecPort", "23483", "tcp",
                "on", "tcpAuthPort", "23412", "tcpAccountingPort", "23413")).formParam("tacacs", "on")
                .formParam("tacacsTls", "on").formParam("tacacsTlsPort", "23449").formParam("tacacsPlain", "on")
                .formParam("tacacsPlainPort", "23450").formParam("dtls", "on").formParam("dtlsPort", "23483").when()
                .post("/vservers/new").then().statusCode(303);
        AuditEntry e = audit.recent(200).stream().filter(x -> "glen".equals(x.objectId())).findFirst().orElseThrow();
        assertEquals("Created virtual server glen (RadSec 23483, DTLS 23483, TCP 23412/23413, TACACS+ 23450/23449)",
                e.sentence());
    }

    @Test
    void aPortFormSaysWhatIsWrongWithEachNumber() {
        String ada = session("ada");
        int writes = FakeVirtualServers.WRITES.size();
        for (Map.Entry<String, String> bad : Map.of("x1", "a port number", "70000", "from 1 to 65535", "0",
                "from 1 to 65535").entrySet()) {
            String page = text(post(ada).formParams(Map.of("name", "glen", "udp", "on", "authPort", bad.getKey(),
                    "accountingPort", "23421", "nasMode", "individual")).when().post("/vservers/new").then().statusCode(200)
                    .extract().asString());
            assertTrue(page.contains(bad.getValue()), bad.getKey() + ": " + page);
        }
        String one = text(post(ada).formParams(Map.of("name", "default", "udp", "on", "authPort", "23420", "accountingPort", "",
                "nasMode", "individual")).when().post("/vservers/new").then().statusCode(200).extract().asString());
        assertTrue(one.contains("RADIUS over UDP has both ports or neither") && one.contains("default is the servers' own"),
                one);
        assertEquals(writes, FakeVirtualServers.WRITES.size());
    }

    @Test
    void takingTheCatchAllAwayIsRecordedWithItsSecret() {
        String ada = session("ada");
        post(ada).formParams(Map.of("version", version(), "udp", "on", "authPort", "23400", "accountingPort", "23401",
                "nasMode", "individual", "password", "ada")).when().post("/vservers/dell/edit").then().statusCode(303);
        AuditEntry e = audit.recent(200).stream().filter(x -> "dell".equals(x.objectId())
                && x.sentence().startsWith("Changed virtual server dell")).findFirst().orElseThrow();
        assertEquals("removed", e.details().get("catch-all secret"));
    }

    @Test
    void whatADeleteStopsIsNotKnownWithoutAnAnswer() {
        String ada = session("ada");
        for (Map.Entry<String, String> x : Map.of("500 {\"error\":\"it broke\"}", "It broke.", "", "does not answer").entrySet()) {
            FakeServerApi.BROKEN.put("GET /virtual-servers/dell/impact", x.getKey());
            assertTrue(text(get(ada, "/vservers/dell/delete")).contains(x.getValue()), x.getKey());
        }
    }

    @Test
    void aTraceThatCannotBeStartedReadOrStoppedSaysSo() {
        String ada = session("ada");
        Map<String, String> reads = Map.of("401 {}", "refused the trace token", "404 {}", "have no trace API", "500 {}",
                "answered 500", "", "trace API does not answer", "200 <html>", "trace API does not answer");
        reads.forEach((answer, words) -> {
            FakeServerApi.BROKEN.put("GET /trace", answer);
            assertTrue(text(get(ada, "/traces")).contains(words), answer);
        });
        FakeServerApi.BROKEN.clear();
        long before = traced();
        Map.of("500 {}", "answered 500", "", "trace API does not answer").forEach((answer, words) -> {
            FakeServerApi.BROKEN.put("POST /trace", answer);
            String start = text(post(ada).formParam("kind", "user").formParam("name", "bob")
                    .formParam("confirmPassword", "ada").when().post("/traces").then().statusCode(200).extract().asString());
            assertTrue(start.contains(words) && start.contains("value=\"bob\""), answer + ": " + start);
            FakeServerApi.BROKEN.put("DELETE /trace", answer);
            String stop = java.net.URLDecoder.decode(post(ada).formParam("whom", "bob").when().post("/traces/t1/stop").then()
                    .statusCode(303).extract().header("Location"), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(stop.contains(words), answer + ": " + stop);
        });
        assertEquals(before, traced(), "nothing started, nothing recorded");
    }

    private long traced() {
        return audit.recent(5000).stream().filter(e -> e.sentence().startsWith("Traced the") || e.sentence()
                .startsWith("Stopped")).count();
    }
}
