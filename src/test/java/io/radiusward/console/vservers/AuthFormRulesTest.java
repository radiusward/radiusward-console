/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** "Who may log in" of a virtual server: what the form refuses, and the settings and secrets it sends. */
class AuthFormRulesTest {

    private static AuthForm.Store store(String name, String type, String path, String url, String user, String password,
            String bindDn, String baseDn, boolean hasPassword) {
        return new AuthForm.Store(name, type, path, url, user, password, bindDn, baseDn, "", false, false, hasPassword);
    }

    private static final AuthForm.Store FILE = store("users", "file", "/etc/users", "", "", "", "", "", false);

    private static AuthForm form(List<String> eap, String certificate, String key, String ca, AuthForm.Revocation r,
            AuthForm.Store... stores) {
        return new AuthForm(true, List.of(stores), eap, certificate, key, ca, "challenge", "6", "1s", r);
    }

    private static Map<String, String> problems(AuthForm f) {
        Map<String, String> out = new TreeMap<>();
        f.check().forEach(p -> out.put(p.field(), p.message()));
        return out;
    }

    private static Map<String, String> ofStores(AuthForm.Store... stores) {
        return problems(form(List.of("md5"), "", "", "", null, stores));
    }

    @Test
    void everyStoreTypeSaysWhatItMisses() {
        assertEquals(Map.of(), ofStores(FILE));
        assertEquals(Set.of("stores"), ofStores().keySet(), "none at all");
        assertEquals(Set.of("stores"), ofStores(store("", "sql", "", "", "", "", "", "", false)).keySet(),
                "an empty row does not count");
        assertEquals(Set.of("store0.path"), ofStores(store("a", "file", "", "", "", "", "", "", false)).keySet());
        assertEquals("two stores with the same name", ofStores(FILE, FILE).get("store1.name"));
        assertTrue(ofStores(store("Staff", "file", "/x", "", "", "", "", "", false)).get("store0.name")
                .contains("lowercase"));
        assertEquals("a users file, SQL or LDAP",
                ofStores(store("a", "http", "", "http://x", "", "", "", "", false)).get("store0.type"));

        assertEquals(Set.of("store0.url"), ofStores(store("a", "sql", "", "", "", "", "", "", false)).keySet());
        String jdbc = "jdbc:postgresql://db/radius";
        assertEquals(Set.of("store0.password"), ofStores(store("a", "sql", "", jdbc, "radius", "", "", "", false)).keySet());
        assertEquals(Map.of(), ofStores(store("a", "sql", "", jdbc, "radius", "", "", "", true)), "the sealed one is kept");
        assertEquals(Map.of(), ofStores(store("a", "sql", "", jdbc, "", "", "", "", false)), "no user, no password");

        assertEquals(Set.of("store0.url", "store0.baseDn"),
                ofStores(store("a", "ldap", "", "dc1", "", "", "", "", false)).keySet());
        assertEquals(Map.of(), ofStores(store("a", "ldap", "", "ldap://dc1", "", "", "", "DC=corp", false)));
        assertEquals("the service account's password",
                ofStores(store("a", "ldap", "", "ldaps://dc1", "", "", "CN=svc", "DC=corp", false)).get("store0.password"));
        assertEquals(Map.of(), ofStores(store("a", "ldap", "", "ldaps://dc1", "", "", "CN=svc", "DC=corp", true)));
        assertEquals(Map.of(), ofStores(store("a", "ldap", "", "ldaps://dc1", "", "pw", "CN=svc", "DC=corp", false)));
    }

    @Test
    void eapNeedsItsCertificateAndRevocationItsCa() {
        assertEquals(Set.of("eap"), problems(form(List.of(), "", "", "", null, FILE)).keySet());
        assertEquals(Set.of("eapCertificate"), problems(form(List.of("peap"), "", "", "", null, FILE)).keySet());
        assertEquals(Set.of("eapKey"), problems(form(List.of("peap"), "/tls/r.pem", "", "", null, FILE)).keySet());
        assertEquals(Map.of(), problems(form(List.of("peap"), "db:radius", "", "", null, FILE)), "its key is stored too");
        assertEquals(Set.of("eapCa"), problems(form(List.of("tls"), "db:radius", "", "", null, FILE)).keySet());
        assertEquals(Set.of("eapRevocation"), problems(form(List.of("peap"), "db:radius", "", "",
                new AuthForm.Revocation("ocsp", "", "", false), FILE)).keySet());
        assertEquals(Set.of("eapCrl"), problems(form(List.of("tls"), "db:radius", "", "db:ca",
                new AuthForm.Revocation("crl", "", " ", false), FILE)).keySet());
        assertEquals(Map.of(), problems(form(List.of("tls"), "db:radius", "", "db:ca",
                new AuthForm.Revocation("ocsp", "", "", true), FILE)), "OCSP asks each certificate's own responder");
        assertEquals(List.of(), new AuthForm(false, List.of(), List.of(), "", "", "", "", "", "").check(),
                "default's settings: nothing of its own to check");
    }

    @Test
    void onlyWhatItsTypeReadsIsSent() {
        AuthForm.Store everything = new AuthForm.Store("s", "ldap", "/p", "ldaps://dc", "u", "pw", "CN=svc", "DC=corp",
                "(uid=%s)", false, false, false);
        assertEquals(Map.of("type", "ldap", "url", "ldaps://dc", "base.dn", "DC=corp", "bind.dn", "CN=svc", "user.filter",
                "(uid=%s)"), everything.settings());
        assertEquals(Map.of("bind.password", "pw"), everything.typedSecrets());
        assertEquals("auth.store.s.bind.password", everything.secretKey());
        AuthForm.Store plain = store("s", "ldap", "", "ldap://dc", "", "", "", "DC=corp", false);
        assertEquals(Map.of("type", "ldap", "url", "ldap://dc", "base.dn", "DC=corp"), plain.settings());
        assertEquals(Map.of(), plain.typedSecrets());
        assertEquals(Map.of("type", "sql", "url", "jdbc:x"), store("s", "sql", "/p", "jdbc:x", "", "", "", "", false).settings());
        assertEquals(Map.of("type", "file", "path", "/etc/users"), FILE.settings());
        assertNull(FILE.secretKey());
        assertEquals("file", store("s", null, "/p", "", "", null, "", "", false).type(), "the form's first choice");
    }

    @Test
    void settingsOfItsOwnStartFromDefaults() {
        AuthForm none = new AuthForm(false, List.of(), List.of(), "", "", "", "", "", "");
        AuthForm unknown = none.startingOwn(null);
        assertTrue(unknown.own() && unknown.stores().size() == 1 && unknown.stores().getFirst().type().equals("file"),
                "default's are not reported: one users file to fill in");
        assertTrue(FILE.type().equals("file") && form(List.of("md5"), "", "", "", null, FILE).startingOwn(null).stores()
                .contains(FILE), "it has its own already: kept");
        List<VirtualServers.Auth.Store> stores = List.of(
                new VirtualServers.Auth.Store("staff", "sql", true, false, "", ""),
                new VirtualServers.Auth.Store("api", "http", false, false, "", ""));
        for (Map.Entry<Long, String> delay : Map.of(-1L, "1s", 0L, "0s", 2000L, "2s", 1500L, "1s", 7000L, "1s").entrySet()) {
            AuthForm f = none.startingOwn(new VirtualServers.Auth(stores, null, "", 8, delay.getKey(), List.of(), List.of(), false, "", true));
            assertEquals(delay.getValue(), f.rejectDelay(), "one the form offers, for " + delay.getKey() + " ms");
            assertEquals(List.of("sql", "file"), f.stores().stream().map(AuthForm.Store::type).toList(),
                    "a type the form does not offer starts as a file");
            assertTrue(f.stores().getFirst().chap() && f.eapMethods().equals(List.of("md5")) && f.totpDigits().equals("8")
                    && f.totpMode().equals("challenge"));
        }
    }

    @Test
    void goingBackToDefaultsLeavesNothingOfItsOwn() {
        Map<String, String> before = Map.of("auth.port", "1812", "auth.stores", "staff", "auth.store.staff.type", "sql",
                "auth.eap.methods", "peap", "accounting.port", "1813");
        AuthForm back = new AuthForm(false, List.of(), List.of(), "", "", "", "", "", "");
        assertEquals(Map.of("auth.port", "1812", "accounting.port", "1813"), back.settings(before));
        Map<String, String> secrets = back.secrets(Set.of("auth.store.staff.password"));
        assertTrue(secrets.containsKey("auth.store.staff.password") && secrets.get("auth.store.staff.password") == null,
                "its sealed password goes too: " + secrets);
        assertFalse(back.settings(before).containsKey("auth.stores"));
    }
}
