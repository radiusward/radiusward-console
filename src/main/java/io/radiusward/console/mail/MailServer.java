/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.mail;

/**
 * Where mail goes out: the mail server settings, as saved or as typed for a test.
 *
 * @param security {@code starttls} (required), {@code tls} (from the first byte) or {@code none}
 */
public record MailServer(String host, int port, String security, String username, String password, String from) {

    public boolean configured() {
        return host != null && !host.isBlank() && from != null && !from.isBlank();
    }

    @Override
    public String toString() { // never the password
        return "MailServer[" + host + ":" + port + " " + security + (username == null || username.isBlank() ? "" : " as " + username) + "]";
    }
}
