/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.Locale;

/** What to do next about a rejected login, by the reason the RADIUS servers gave. */
final class LoginHints {

    private LoginHints() {}

    /** What to do next about a reject, by its reason (the servers' words, as the log has them). */
    static String hintFor(String reason) {
        if (reason == null) {
            return null;
        }
        String r = reason.toLowerCase(Locale.ROOT);
        if (r.equals("credentials or method rejected")) {
            return "The server rejected it without a more precise reason: most often a wrong password inside an EAP"
                    + " method, or a method the user's store cannot check. Test this login with the same method, or"
                    + " look at the user's other logins for a clearer reason.";
        }
        if (r.startsWith("wrong password")) {
            return "The password did not match the store's. Several in a row from one device often mean an old password"
                    + " saved on it.";
        }
        if (r.startsWith("user not in any store")) {
            return "No identity store of this virtual server knows the name: check its spelling and realm, or which"
                    + " stores the virtual server uses (its Authentication tab).";
        }
        if (r.contains("not allowed for the user's store") || r.contains("which chap needs")
                || r.contains("which ms-chap nee")) {
            return "The store holds the password in a form this method cannot check. Use a method the store supports,"
                    + " or store the password so (the virtual server's Authentication tab).";
        }
        if (r.startsWith("outside login-time")) {
            return "A Login-Time on the user or a group allows logins only at certain hours.";
        }
        if (r.startsWith("usage limit reached")) {
            return "The user used up their time or data for the period; it resets when the period ends.";
        }
        if (r.startsWith("simultaneous-use")) {
            return "The user has as many sessions as allowed: one must end first (Active sessions).";
        }
        if (r.startsWith("identity store unavailable") || r.startsWith("usage counter unavailable")
                || r.startsWith("ip pool unavailable")) {
            return "A database or directory the server needs did not answer: every user of it is rejected until it"
                    + " does. Settings → Connections, and the server's own log.";
        }
        if (r.startsWith("ip pool has no free address") || r.startsWith("no such pool")) {
            return "No address to hand out: the pool is full or missing (the virtual server's pools).";
        }
        if (r.contains("totp") || r.startsWith("no totp code")) {
            return "The one-time code was missing, wrong or used already. With PAP, the code is typed after the"
                    + " password.";
        }
        if (r.startsWith("expired")) {
            return "The account's expiry date has passed.";
        }
        if (r.startsWith("auth-type := reject") || r.startsWith("rejected by a rule")) {
            return "A rule rejects this user on purpose (Auth-Type := Reject, or a TACACS+ rule).";
        }
        if (r.startsWith("realm not known here")) {
            return "The name's realm is neither served here nor proxied: check the realm, or add it (Realms).";
        }
        if (r.startsWith("client certificate revoked")) {
            return "The certificate is on its CA's revocation list: right for a lost device. Otherwise give the device a"
                    + " new certificate.";
        }
        if (r.startsWith("client certificate expired") || r.startsWith("client certificate not valid yet")) {
            return "The device's certificate is outside its dates: renew it, or check the clock of the RADIUS server.";
        }
        if (r.startsWith("client certificate's revocation status unknown")) {
            return "The server could not tell whether the certificate is revoked: its CA's revocation list is missing or"
                    + " out of date, or the OCSP responder did not answer. Everybody with a certificate of that CA is"
                    + " rejected until it is there.";
        }
        if (r.startsWith("client certificate")) {
            return "The server does not trust the device's certificate: check that the CA that issued it is among the"
                    + " trusted CAs, and that it is made for client authentication.";
        }
        if (r.startsWith("no client certificate")) {
            return "The device sent no certificate: none is installed, or none from a CA this server trusts.";
        }
        if (r.startsWith("identity is not a name of the client certificate")) {
            return "The device gave a name its certificate does not carry: set its identity to a name in the"
                    + " certificate.";
        }
        if (r.startsWith("server certificate refused")) {
            return "The device does not trust this server's certificate: install its CA on the device, and check the"
                    + " server name set there and the certificate's dates.";
        }
        if (r.startsWith("tls handshake failed")) {
            return "The device and the server could not agree on a TLS connection: often an old device without the TLS"
                    + " versions the server allows. A trace shows the details.";
        }
        if (r.startsWith("eap method failed")) {
            return "The EAP conversation failed: often a certificate the device does not trust, or a client certificate"
                    + " the server does not.";
        }
        return null;
    }
}
