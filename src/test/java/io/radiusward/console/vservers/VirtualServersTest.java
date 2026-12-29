/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.common.api.RadiuswardApi;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class VirtualServersTest {

    private static VirtualServers reader(String token, Supplier<String> answer) {
        VirtualServers v = new VirtualServers();
        v.token = java.util.Optional.of(token);
        v.serverUrl = java.util.Optional.of("http://radius-1:9190");
        v.api = new RadiuswardApi() {
            public Response health() { return null; }
            public Response ready() { return null; }
            public String state() { return null; }
            public String virtualServers() { return answer.get(); }
            public String virtualServer(String name) { return answer.get(); }
            public String disconnect(String user) { return null; }
            public String update(String user, String attributes) { return null; }
        };
        return v;
    }

    private static String problem(String token, Supplier<String> answer) {
        VirtualServers.Reading r = reader(token, answer).all();
        assertTrue(!r.ok());
        return r.problem();
    }

    @Test
    void everyWayOfNotGettingThemSaysWhatToDo() {
        assertTrue(problem("", () -> "{}").contains("set RADIUSWARD_CONFIG_API_TOKEN"));
        assertTrue(problem("t", () -> {
            throw new WebApplicationException(Response.status(401).build());
        }).contains("refused the token"));
        assertTrue(problem("t", () -> {
            throw new WebApplicationException(Response.status(404).build());
        }).contains("from before virtual servers"));
        assertTrue(problem("t", () -> {
            throw new WebApplicationException(Response.status(500).build());
        }).contains("answered 500"));
        assertTrue(problem("t", () -> {
            throw new ProcessingException("refused");
        }).contains("http://radius-1:9190 does not answer"));
        assertTrue(problem("t", () -> "not json").contains("is not their management API"));
    }

    @Test
    void oneNumberOverUdpAndTcpIsTwoCounters() {
        VirtualServers v = reader("t", () -> "{\"virtualServers\":[{\"name\":\"default\",\"ports\":["
                + "{\"socket\":\"accounting\",\"transport\":\"udp\",\"port\":1813,\"requests\":33},"
                + "{\"socket\":\"accounting\",\"transport\":\"tcp\",\"port\":1813}],\"nas\":[]}]}");
        v.all();
        assertEquals("0.0", v.all().servers().getFirst().rate());
    }

    @Test
    void ratesComeFromTwoReadingsAndAreFormattedForPeople() {
        long[] requests = {100};
        VirtualServers v = reader("t", () -> "{\"virtualServers\":[{\"name\":\"default\",\"host\":\"::\",\"ports\":"
                + "[{\"socket\":\"accounting\",\"port\":1813,\"state\":\"listening\",\"requests\":" + requests[0]
                + "}],\"nas\":[]}]}");
        VirtualServers.VirtualServer first = v.all().servers().getFirst();
        assertEquals("—", first.rate());
        assertEquals("all addresses", first.listensOn());
        assertEquals(-1, first.authPort());
        requests[0] = 100_000_000;
        assertTrue(!v.all().servers().getFirst().rate().equals("—"));
        requests[0] = 5; // the server restarted: counts from zero, no rate
        assertEquals("—", v.all().servers().getFirst().rate());
        assertEquals("1,180", VirtualServers.format(1180.4));
        assertEquals("12", VirtualServers.format(12.2));
        assertEquals("0.5", VirtualServers.format(0.5));
    }
}
