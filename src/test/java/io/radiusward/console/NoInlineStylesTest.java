/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The console's Content-Security-Policy ({@code style-src 'self'}) makes browsers ignore {@code style} attributes, so a
 * page's layout written inline looks right in a template and is lost in the browser. Layout goes in the stylesheet.
 * E-mails are left out: a mail client needs them inline, and the policy does not reach it.
 */
class NoInlineStylesTest {

    private static final Pattern STYLE = Pattern.compile("<[a-zA-Z][^>]*\\sstyle=\"");

    @Test
    void noPageTemplateStylesInline() throws Exception {
        Path templates = Path.of("src/main/resources/templates");
        List<String> found;
        try (Stream<Path> files = Files.walk(templates)) {
            found = files.filter(p -> p.toString().endsWith(".html"))
                    .filter(p -> !templates.relativize(p).startsWith("mail"))
                    .filter(p -> {
                        try {
                            return STYLE.matcher(Files.readString(p)).find();
                        } catch (java.io.IOException e) {
                            throw new IllegalStateException(e);
                        }
                    })
                    .map(p -> templates.relativize(p).toString())
                    .sorted()
                    .toList();
        }
        assertEquals(List.of(), found, "style attributes the browser ignores: move them into console.css");
    }
}
