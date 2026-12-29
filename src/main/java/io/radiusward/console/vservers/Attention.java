/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

/**
 * One thing on the Overview that needs someone (the mockup overview.html): what is wrong, what it means, and where it is
 * seen or changed. {@code fix} is the button of an admin, {@code look} of everyone else; {@code how}, when it is not
 * {@code null}, are the lines to change in the servers' configuration file, for what the console cannot change.
 */
public record Attention(Severity severity, String title, String detail, String href, String fix, String look,
        String how) {

    /** How bad it is, the worst first. */
    public enum Severity {
        BAD("bad", "✕", "Critical"),
        WARN("warn", "!", "Warning"),
        INFO("info", "i", "Note");

        private final String tone;
        private final String sign;
        private final String word;

        Severity(String tone, String sign, String word) {
            this.tone = tone;
            this.sign = sign;
            this.word = word;
        }

        public String tone() {
            return tone;
        }

        public String sign() {
            return sign;
        }

        public String word() {
            return word;
        }
    }

    /** Something everyone looks at on the same page, whoever may change it there. */
    static Attention see(Severity severity, String title, String detail, String href, String look) {
        return new Attention(severity, title, detail, href, look, look, null);
    }

    static Attention inTheFile(Severity severity, String title, String detail, String how) {
        return new Attention(severity, title, detail, null, null, null, how);
    }

    public String button(boolean admin) {
        return admin ? fix : look;
    }

    /** Names its field on the page: the same at every refresh. */
    public String key() {
        return Integer.toHexString(title.hashCode());
    }

    public long howLines() {
        return how.lines().count();
    }
}
