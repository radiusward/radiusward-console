/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A mail server on this machine for the tests: takes every mail and keeps what it was told; nothing leaves the test. */
final class FakeSmtp implements AutoCloseable {

    /** How it behaves: takes mail, refuses the login, refuses the recipient, or never says a word. */
    enum Mood { TAKES, NO_LOGIN, NO_RECIPIENT, SILENT }

    private final ServerSocket socket;
    private final Mood mood;
    private final List<Socket> open = new CopyOnWriteArrayList<>();
    /** Every line the client sent, in order. */
    final List<String> lines = new CopyOnWriteArrayList<>();

    FakeSmtp(Mood mood) throws IOException {
        this.mood = mood;
        socket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    Socket s = socket.accept();
                    open.add(s);
                    Thread.ofVirtual().start(() -> talk(s));
                }
            } catch (IOException closed) {
                // the test is over
            }
        });
    }

    int port() {
        return socket.getLocalPort();
    }

    String told() {
        return String.join("\n", lines);
    }

    private void talk(Socket s) {
        try (s;
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                PrintStream out = new PrintStream(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
            if (mood == Mood.SILENT) {
                in.readLine();
                return;
            }
            out.print("220 fake ESMTP\r\n");
            boolean data = false;
            for (String l = in.readLine(); l != null; l = in.readLine()) {
                lines.add(l);
                if (data) {
                    if (l.equals(".")) {
                        data = false;
                        out.print("250 kept\r\n");
                    }
                    continue;
                }
                String c = l.length() < 4 ? l : l.substring(0, 4);
                switch (c) {
                    case "EHLO" -> out.print("250-fake\r\n250 AUTH PLAIN\r\n");
                    case "AUTH" -> out.print(mood == Mood.NO_LOGIN ? "535 5.7.8 wrong user or password\r\n" : "235 in\r\n");
                    case "RCPT" -> out.print(mood == Mood.NO_RECIPIENT ? "550 5.1.1 no such mailbox\r\n" : "250 ok\r\n");
                    case "DATA" -> {
                        data = true;
                        out.print("354 go on\r\n");
                    }
                    case "QUIT" -> {
                        out.print("221 bye\r\n");
                        return;
                    }
                    default -> out.print("250 ok\r\n");
                }
            }
        } catch (IOException e) {
            // the client left
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
        for (Socket s : open) {
            s.close();
        }
    }
}
