/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The RADIUS servers' refusals in the words of the people who read them: "TACACS+ is not enabled on the RADIUS
 * servers" rather than "needs tacacs.enabled". The setting's name stays in brackets for whoever runs the servers;
 * a message not known here is shown as the servers wrote it.
 */
final class ServerWords {

    private ServerWords() {}

    /** A switch the servers start with, and what it is called. */
    private static final Map<String, String> SWITCHES = new LinkedHashMap<>();

    /** A port of {@code default} (the servers' own keys), and what it is called. */
    private static final Map<String, String> DEFAULT_PORTS = new LinkedHashMap<>();

    static {
        SWITCHES.put("tacacs.enabled", "TACACS+");
        SWITCHES.put("radsec.dtls.enabled", "RADIUS over DTLS");
        SWITCHES.put("radsec.enabled", "RadSec");
        SWITCHES.put("radius.tcp.enabled", "RADIUS over TCP");
        SWITCHES.put("server.auth.enabled", "Authentication");
        DEFAULT_PORTS.put("server.auth.port", "its authentication port");
        DEFAULT_PORTS.put("server.listen.port", "its accounting port");
        DEFAULT_PORTS.put("radsec.dtls.port", "its DTLS port");
        DEFAULT_PORTS.put("radsec.port", "its RadSec port");
        DEFAULT_PORTS.put("radius.tcp.auth.port", "its TCP authentication port");
        DEFAULT_PORTS.put("radius.tcp.acct.port", "its TCP accounting port");
        DEFAULT_PORTS.put("tacacs.tls.port", "its TACACS+ TLS port");
        DEFAULT_PORTS.put("tacacs.plain.port", "its TACACS+ port");
    }

    private static final Pattern NEEDS = Pattern.compile("needs ([a-z.]+\\.enabled)(?: \\([^)]*\\))?");
    private static final Pattern TAKEN_BY_OTHER =
            Pattern.compile("already taken by virtual-server\\.([a-z0-9-]+)\\.([a-z.]+)");
    private static final Pattern TAKEN = Pattern.compile("already taken by ([a-z.]+port)");

    /** {@code message} in plain words, where it is one the console knows. */
    static String plain(String message) {
        if (message == null) {
            return null;
        }
        Matcher needs = NEEDS.matcher(message);
        if (needs.find() && SWITCHES.containsKey(needs.group(1))) {
            return SWITCHES.get(needs.group(1)) + " is not enabled on the RADIUS servers (" + needs.group(1)
                    + "): leave it off here, or have it enabled there first";
        }
        Matcher other = TAKEN_BY_OTHER.matcher(message);
        if (other.find()) {
            return message.substring(0, other.start()) + "already used by the virtual server " + other.group(1);
        }
        Matcher taken = TAKEN.matcher(message);
        if (taken.find() && DEFAULT_PORTS.containsKey(taken.group(1))) {
            return message.substring(0, taken.start()) + "already used by the virtual server default ("
                    + DEFAULT_PORTS.get(taken.group(1)) + ")";
        }
        return message;
    }
}
