/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settingspage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.radiusward.console.accounting.AccountingDatabase;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What Settings → Connections says of each connection, by how it answers. */
class ConnectionsTest {

    private static Connections serverAt(String url) {
        Connections c = new Connections();
        c.serverApi = Optional.ofNullable(url);
        return c;
    }

    @Test
    void theServersApiIsReadyNotReadySilentOrNotSet() throws Exception {
        assertEquals("off", serverAt(null).serverApi().state());
        int[] status = {200};
        HttpServer api = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        api.createContext("/ready", x -> {
            x.sendResponseHeaders(status[0], -1);
            x.close();
        });
        api.start();
        String url = "http://127.0.0.1:" + api.getAddress().getPort();
        try {
            Connections.Check ok = serverAt(url + "/").serverApi();
            assertTrue(ok.ok() && ok.detail().startsWith("ready, answers in "), ok.toString());
            assertEquals(url, ok.where(), "without the slash at its end");
            status[0] = 503;
            Connections.Check notReady = serverAt(url).serverApi();
            assertEquals("warn answers 503: not ready", notReady.state() + " " + notReady.detail());
        } finally {
            api.stop(0);
        }
        Thread.currentThread().interrupt();
        assertEquals("bad", serverAt(url).serverApi().state());
        assertTrue(Thread.interrupted(), "the console being stopped is not forgotten");
        Connections.Check gone = serverAt(url).serverApi();
        assertEquals("bad connection refused: nothing listens there", gone.state() + " " + gone.detail());
        assertEquals("bad", serverAt("not a url").serverApi().state(), "a typing mistake is said, not thrown");
    }

    private static Connections accounting(boolean available, AccountingDatabase.Access access, SQLException failure) {
        Connections c = new Connections();
        c.accounting = new AccountingDatabase() {
            @Override
            public boolean available() {
                return available;
            }

            @Override
            public String where() {
                return "db:5432/radius";
            }

            @Override
            public Access access() throws SQLException {
                if (failure != null) {
                    throw failure;
                }
                return access;
            }
        };
        return c;
    }

    @Test
    void theAccountingDatabaseIsReadOnlyWritableEmptyOrGone() {
        assertEquals("off", accounting(false, null, null).accountingDatabase().state());
        Connections.Check ok = accounting(true, new AccountingDatabase.Access("reader", List.of("auth_log",
                "accounting_session"), List.of()), null).accountingDatabase();
        assertTrue(ok.ok() && ok.detail().startsWith("read-only as reader, answers in ")
                && ok.detail().endsWith("; auth_log, accounting_session"), ok.toString());
        Connections.Check empty = accounting(true, new AccountingDatabase.Access("reader", List.of(), List.of()), null)
                .accountingDatabase();
        assertTrue(empty.ok() && empty.detail().contains("no tables yet"), empty.toString());
        Connections.Check writes = accounting(true, new AccountingDatabase.Access("radius", List.of("auth_log"),
                List.of("auth_log")), null).accountingDatabase();
        assertEquals("warn", writes.state(), "a user that could change the records");
        assertTrue(writes.detail().startsWith("user radius may change auth_log"), writes.detail());
        Connections.Check gone = accounting(true, null, new SQLException("no", new java.net.UnknownHostException("db")))
                .accountingDatabase();
        assertEquals("bad unknown host name", gone.state() + " " + gone.detail());
        assertEquals("db:5432/radius", gone.where());
    }

    @Test
    void aPortThatOnlyAcceptsIsNoAnswer() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Connections.Check c = serverAt("http://127.0.0.1:" + silent.getLocalPort()).serverApi();
            assertEquals("bad no answer within 3 s", c.state() + " " + c.detail());
        }
    }
}
