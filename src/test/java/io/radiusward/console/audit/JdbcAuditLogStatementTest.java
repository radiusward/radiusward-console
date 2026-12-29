/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/** Without a database: what is left open when a statement does not take a value. */
class JdbcAuditLogStatementTest {

    @Test
    void aStatementThatRefusesAValueIsClosedWithItsConnection() {
        List<String> closed = new ArrayList<>();
        SQLException refused = new SQLException("no such type");
        PreparedStatement st = proxy(PreparedStatement.class, (p, m, a) -> switch (m.getName()) {
            case "setObject", "setArray" -> throw refused;
            case "close" -> {
                closed.add("statement");
                yield null;
            }
            default -> null;
        });
        Connection c = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
            case "prepareStatement" -> st;
            case "close" -> {
                closed.add("connection");
                yield null;
            }
            default -> null;
        });
        JdbcAuditLog log = new JdbcAuditLog(proxy(DataSource.class, (p, m, a) -> c));
        var query = new AuditLog.Query(Set.of(), null, null, null, null, null, null, null, null, 5);

        assertSame(refused, assertThrows(IllegalStateException.class, () -> log.search(query)).getCause());
        assertEquals(List.of("statement", "connection"), closed);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler h) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, h));
    }
}
