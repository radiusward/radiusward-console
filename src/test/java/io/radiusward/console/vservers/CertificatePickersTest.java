/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The choices of the EAP certificate and CA: default's once each, the stored ones, and what is set now. */
class CertificatePickersTest {

    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    private static Certificates.Cert cert(String cn, boolean ca) {
        return new Certificates.Cert("CN=" + cn, "CN=Root", List.of(), "EC", 256, ca, List.of(), "1", cn, NOW,
                NOW.plusSeconds(86_400 * 90));
    }

    /** A context of default: {@code use}, the certificate and CA it is set to, each with one loaded or none. */
    private static Certificates.Context context(String use, String certificate, String ca, boolean loaded) {
        return new Certificates.Context(1, use, use, "default", certificate, "", ca, "", false, null, null, NOW, 0, 0, null,
                null, loaded ? List.of(cert(use + ".example", false)) : List.of(),
                loaded ? List.of(cert(use + " CA", true)) : List.of());
    }

    private static Certificates.Stored stored(String name, Certificates.Cert cert) {
        return new Certificates.Stored(name, "server", 1, NOW, "ada", List.of(), List.of(), true, List.of(cert), List.of(),
                List.of());
    }

    private static Certificates.Page page(Certificates.Context... contexts) {
        Certificates.Cert guest = cert("guest.example", false);
        Certificates.Cert devices = cert("Devices CA", true);
        List<Certificates.ServerRow> rows = new java.util.ArrayList<>();
        rows.add(new Certificates.ServerRow("a", null, List.of(guest), List.of(), List.of(), NOW, java.util.Set.of(),
                List.of()));
        rows.add(new Certificates.ServerRow("b", stored("guest", guest), List.of(guest), List.of(), List.of(), NOW,
                java.util.Set.of(), List.of()));
        rows.add(new Certificates.ServerRow("c", stored("unread", guest), List.of(), List.of(), List.of(), NOW,
                java.util.Set.of(), List.of()));
        return new Certificates.Page(rows, List.of(new Certificates.CaRow("d", stored("devices", devices), List.of(devices),
                List.of(), List.of()), new Certificates.CaRow("e", null, List.of(devices), List.of(), List.of())),
                List.of(new Certificates.Server(1, true, false, NOW, List.of(contexts))), null, NOW);
    }

    /** The choices of picker {@code which} (0: certificate, 1: CA), the chosen one in brackets. */
    private static String choices(int which, String certificate, String ca, Certificates.Page page) {
        AuthForm form = new AuthForm(true, List.of(), List.of(), certificate, "", ca, "", "", "");
        return CertificatePickers.eap(form, page, "harbour").get(which).options().stream()
                .map(o -> o.selected() ? "[" + o.value() + "]" : o.value()).collect(Collectors.joining(" "));
    }

    @Test
    void whatIsSetNowIsAlwaysOneOfTheChoices() {
        Certificates.Page none = page();
        assertEquals("[] db:guest file", choices(0, "", "", none));
        assertEquals(" [db:guest] file", choices(0, "db:guest", "", none));
        assertEquals(" db:guest [db:gone] file", choices(0, "db:gone", "", none), "not reported now: kept");
        assertEquals(" db:guest [file]", choices(0, "/etc/a.pem", "", none));
        assertEquals("[] db:devices file", choices(1, "", "", none));
        assertEquals(" [db:devices] file", choices(1, "", "db:devices", none));
        assertEquals(" db:devices [db:gone] file", choices(1, "", "db:gone", none));
        assertEquals(" db:devices [file]", choices(1, "", "/etc/ca.pem", none));
    }

    @Test
    void defaultsAreOfferedOnceEach() {
        Certificates.Page page = page(context("eap", "/etc/eap.pem", null, true), context("radsec", "/etc/eap.pem",
                "db:dev", false), context("tacacs", "db:tac", "db:dev", false));
        String certificates = choices(0, "/etc/eap.pem", "db:dev", page);
        assertEquals(1, certificates.split("\\[", -1).length - 1, certificates);
        assertEquals(" [default] default:tacacs db:guest file", certificates, "RadSec shows EAP's: once");
        assertEquals(" [default:radsec] db:devices file", choices(1, "/etc/eap.pem", "db:dev", page), "EAP has no CA");
        List<String> texts = CertificatePickers.eap(new AuthForm(true, List.of(), List.of(), "", "", "", "", "", ""), page,
                "harbour").getFirst().options().stream().map(CertificatePickers.Option::text).toList();
        assertEquals("eap.example — default's EAP certificate (file)", texts.get(1));
        assertEquals("db:tac — default's TACACS+ certificate", texts.get(2), "not loaded: by its setting");
    }
}
