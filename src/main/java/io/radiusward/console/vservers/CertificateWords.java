/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeSet;

/** The words of the Certificates pages: what a setting is for, whose devices a CA is for, how long until. */
final class CertificateWords {

    private CertificateWords() {}

    /** What a setting family is for, in words: {@code radsec.} → RadSec · DTLS. */
    static String family(String prefix) {
        return switch (prefix) {
            case "auth.eap.tls.", "auth.", "eap." -> "EAP";
            case "radsec." -> "RadSec · DTLS";
            case "tacacs.tls.", "tacacs." -> "TACACS+ over TLS";
            default -> prefix.endsWith(".") ? prefix.substring(0, prefix.length() - 1) : prefix;
        };
    }

    /** Whose certificates a CA is trusted for, by family. */
    static String devices(String family) {
        return switch (family) {
            case "eap", "auth" -> "EAP-TLS laptops and phones";
            case "radsec" -> "RadSec and DTLS devices";
            case "tacacs" -> "TACACS+ over TLS devices";
            default -> family;
        };
    }

    /** {@code rv-e2e, rv-all and 3 more}; empty for none. */
    static String inheritedWords(List<String> names) {
        if (names.isEmpty()) {
            return "";
        }
        if (names.size() <= 3) {
            return String.join(", ", names);
        }
        return String.join(", ", names.subList(0, 2)) + " and " + (names.size() - 2) + " more";
    }

    /** How long until {@code at}, in words: {@code in 6 days}, {@code in 18 h}, {@code 2 h ago}. */
    static String in(Instant at) {
        long s = Duration.between(Instant.now(), at).toSeconds();
        long a = Math.abs(s);
        String span = a < 3600 ? a / 60 + " min" : a < 172_800 ? a / 3600 + " h" : a / 86_400 + " days";
        return s >= 0 ? "in " + span : span + " ago";
    }

    /** The virtual servers of a certificate or CA: those that loaded or name it, and those that use default's. */
    static List<String> virtualServers(List<LoadedServer.Context> contexts, StoredCertificate stored,
            List<String> inherited) {
        TreeSet<String> out = new TreeSet<>(inherited);
        contexts.forEach(c -> out.add(c.virtualServer()));
        if (stored != null) {
            stored.usedBy().forEach(u -> out.add(u.virtualServer()));
        }
        return List.copyOf(out);
    }

    /** The names shown as badges: up to three, else the first. */
    static List<String> badges(List<String> names) {
        return names.size() <= 3 ? names : names.subList(0, 1);
    }
}
