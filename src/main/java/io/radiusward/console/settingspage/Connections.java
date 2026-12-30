/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settingspage;

import io.agroal.api.AgroalDataSource;
import io.radiusward.console.WebAddress;
import io.radiusward.console.mail.Mail;
import io.radiusward.console.mail.MailServer;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.sso.SsoConfig;
import io.radiusward.console.sso.SsoDiscovery;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Whether what the console connects to answers now: its database, the RADIUS servers' management API, the mail
 * server and the sign-on provider. Checked at once, each within a few seconds, so one that does not answer never
 * holds up the others; the addresses come from the configuration and Settings.
 */
@ApplicationScoped
public class Connections {

    static final Duration WAIT = Duration.ofSeconds(3);

    /** One connection: what, where, what for, and how it answered. */
    public record Check(String to, String where, String usedFor, String state, String detail) {

        public boolean ok() {
            return state.equals("ok");
        }
    }

    @Inject
    Instance<AgroalDataSource> db;

    @ConfigProperty(name = "console.store", defaultValue = "jdbc")
    String store;

    @ConfigProperty(name = "quarkus.datasource.jdbc.url")
    java.util.Optional<String> jdbcUrl;

    @ConfigProperty(name = "quarkus.rest-client.radiusward.url")
    java.util.Optional<String> serverApi;

    @Inject
    Settings settings;

    @Inject
    io.radiusward.console.accounting.AccountingDatabase accounting;

    @Inject
    SsoConfig sso;

    @Inject
    SsoDiscovery discovery;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(WAIT).build();

    public List<Check> checkAll() {
        List<Supplier<Check>> checks =
                new ArrayList<>(List.of(this::database, this::serverApi, this::accountingDatabase, this::mailServer));
        if (sso.configured()) {
            checks.add(this::provider);
        }
        List<CompletableFuture<Check>> running = checks.stream().map(CompletableFuture::supplyAsync).toList();
        List<Check> out = new ArrayList<>();
        for (int i = 0; i < running.size(); i++) {
            try {
                out.add(running.get(i).get(WAIT.toSeconds() + 2, TimeUnit.SECONDS));
            } catch (Exception e) {
                interruptedAgain(e);
                out.add(new Check(List.of("The console's database", "RADIUS servers' API", "Accounting and login log",
                        "Mail server", "Sign-on provider").get(i),
                        "", "", "bad", "no answer within " + (WAIT.toSeconds() + 2) + " s"));
            }
        }
        return out;
    }

    Check database() {
        String where = jdbcUrl.orElse("").replaceFirst("^jdbc:", "").replaceAll("[?;].*", "");
        if (!"jdbc".equals(store)) {
            return new Check("The console's database", "in memory", "team, sessions, audit log, settings", "warn",
                    "development only: nothing is kept across a restart");
        }
        long started = System.nanoTime();
        try (Connection c = db.get().getConnection()) {
            boolean valid = c.isValid((int) WAIT.toSeconds());
            return new Check("The console's database", where, "team, sessions, audit log, settings", valid ? "ok" : "bad",
                    valid ? "answers in " + ms(started) : "the connection is not valid");
        } catch (Exception e) {
            return new Check("The console's database", where, "team, sessions, audit log, settings", "bad", reason(e));
        }
    }

    /**
     * The RADIUS servers' PostgreSQL, read-only: whether it answers, which of the tables the console reads exist, and a
     * warning when its user could change one of them.
     */
    Check accountingDatabase() {
        String to = "Accounting and login log";
        String usedFor = "TACACS+ commands, login log, sessions";
        if (!accounting.available()) {
            return new Check(to, "not set", usedFor, "off",
                    "not set when the console was installed (RADIUSWARD_ACCOUNTING_DB_URL): those pages stay empty");
        }
        long started = System.nanoTime();
        try {
            io.radiusward.console.accounting.AccountingDatabase.Access a = accounting.access();
            if (!a.writable().isEmpty()) {
                return new Check(to, accounting.where(), usedFor, "warn", "user " + a.user() + " may change "
                        + String.join(", ", a.writable()) + ": give the console a user that may only read them");
            }
            return new Check(to, accounting.where(), usedFor, "ok", "read-only as " + a.user() + ", answers in "
                    + ms(started) + (a.found().isEmpty() ? "; no tables yet: the sink and the login log create them"
                            : "; " + String.join(", ", a.found())));
        } catch (Exception e) {
            return new Check(to, accounting.where(), usedFor, "bad", reason(e));
        }
    }

    Check serverApi() {
        String base = WebAddress.withoutEndSlashes(serverApi.orElse(""));
        if (base.isEmpty()) {
            return new Check("RADIUS servers' API", "not set", "state, disconnect, change of authorization", "off",
                    "not set when the console was installed (RADIUSWARD_API_URL)");
        }
        long started = System.nanoTime();
        try {
            HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(base + "/ready")).timeout(WAIT).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            return new Check("RADIUS servers' API", base, "state, disconnect, change of authorization",
                    r.statusCode() == 200 ? "ok" : "warn",
                    r.statusCode() == 200 ? "ready, answers in " + ms(started) : "answers " + r.statusCode() + ": not ready");
        } catch (Exception e) {
            interruptedAgain(e);
            return new Check("RADIUS servers' API", base, "state, disconnect, change of authorization", "bad", reason(e));
        }
    }

    Check mailServer() {
        MailServer m = Mail.server(settings);
        if (!m.configured()) {
            return new Check("Mail server", "not set", "password reset mails", "off", "set it in Mail server above");
        }
        long started = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(m.host().strip(), m.port()), (int) WAIT.toMillis());
            return new Check("Mail server", m.host() + ":" + m.port() + " · " + m.security(), "password reset mails", "ok",
                    "accepts connections, in " + ms(started) + " (Send a test mail checks the login too)");
        } catch (Exception e) {
            return new Check("Mail server", m.host() + ":" + m.port(), "password reset mails", "bad", reason(e));
        }
    }

    Check provider() {
        long started = System.nanoTime();
        try {
            String issuer = discovery.document(sso.issuer(), true).getString("issuer", "");
            boolean same = WebAddress.withoutEndSlashes(issuer).equals(WebAddress.withoutEndSlashes(sso.issuer()));
            return new Check("Sign-on provider", sso.issuer(), "sign-in with " + sso.label() + (sso.enabled() ? "" : " (off)"),
                    same ? "ok" : "warn", same ? "answers in " + ms(started) : "answers, but calls itself " + issuer);
        } catch (Exception e) {
            return new Check("Sign-on provider", sso.issuer(), "sign-in with " + sso.label(), "bad", reason(e));
        }
    }

    private static String ms(long started) {
        return (System.nanoTime() - started) / 1_000_000 + " ms";
    }

    /** Keeps the thread's interrupt, which the exception cleared: whoever stops the console still sees it. */
    private static void interruptedAgain(Exception e) {
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
    }

    static String reason(Exception e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof java.net.http.HttpTimeoutException || c instanceof java.net.SocketTimeoutException) {
                return "no answer within " + WAIT.toSeconds() + " s";
            }
            if (c instanceof java.net.UnknownHostException) {
                return "unknown host name";
            }
            if (c instanceof java.net.ConnectException) {
                return "connection refused: nothing listens there";
            }
        }
        Throwable t = e;
        while (t.getCause() != null && (t.getMessage() == null || t.getMessage().isBlank())) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return "no answer: " + (m == null || m.isBlank() ? t.getClass().getSimpleName() : m);
    }
}
