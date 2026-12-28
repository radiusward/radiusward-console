/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.TemplateInstance;
import io.radiusward.console.operator.Acting;
import jakarta.ws.rs.core.MultivaluedMap;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * What the pages share that act on the rows ticked in a list (users, devices, NAS clients, held addresses, sessions):
 * the password asked for, one written after the other with what became of each, and the way back to the list.
 */
public final class Bulk {

    private Bulk() {}

    /**
     * What became of one: {@code changed}, {@code unchanged} or {@code refused}, and why. {@code silent}: refused as
     * the servers did not answer, so the others are not tried.
     */
    public record Done(String name, String result, String note, boolean silent) {

        static Done changed(String name, String note) {
            return new Done(name, "changed", note, false);
        }

        static Done unchanged(String name, String note) {
            return new Done(name, "unchanged", note, false);
        }

        static Done refused(String name, String note) {
            return new Done(name, "refused", note, false);
        }

        static Done silent(String name, String note) {
            return new Done(name, "refused", note, true);
        }

        boolean changed() {
            return result.equals("changed");
        }

        /** A device's name as the list shows it: {@code aa:bb:cc:dd:ee:ff}. */
        public String macText() {
            return DeviceLog.shown(name);
        }
    }

    /** Changes one after the other; after servers that do not answer none is tried: each would wait for its timeout. */
    static <T> List<Done> each(Iterable<T> all, Function<T, String> name, Function<T, Done> change) {
        List<Done> out = new ArrayList<>();
        boolean silent = false;
        for (T one : all) {
            Done d = silent ? Done.refused(name.apply(one), "Not tried: the servers did not answer for the one before.")
                    : change.apply(one);
            silent |= d.silent();
            out.add(d);
        }
        return out;
    }

    /** The results and how many of each, as the pages show them; none before anything was changed. */
    static TemplateInstance results(TemplateInstance page, List<Done> done) {
        return page.data("done", done).data("changed", count(done, "changed")).data("unchanged", count(done, "unchanged"))
                .data("refused", count(done, "refused"));
    }

    private static long count(List<Done> done, String result) {
        return done.stream().filter(d -> d.result().equals(result)).count();
    }

    /** The password typed with the form: {@code everyTime}, or only when it was not typed lately. */
    static Acting.Confirmation confirm(Acting acting, MultivaluedMap<String, String> f, boolean everyTime, String what) {
        return everyTime ? acting.confirm(f.getFirst("confirmPassword"), f.getFirst("code"), what)
                : acting.confirmUnlessRecent(f.getFirst("confirmPassword"), f.getFirst("code"), what);
    }

    /** Whether the form asks for it. */
    static boolean asks(Acting acting, boolean everyTime) {
        return everyTime || !acting.actor().stepUpFresh(Instant.now());
    }

    /** Field {@code name} when it is what {@code allowed} takes, a list's filters for the way back to it; else empty. */
    static String kept(MultivaluedMap<String, String> f, String name, Pattern allowed) {
        String v = text(f, name);
        return allowed.matcher(v).matches() ? v : "";
    }

    static String text(MultivaluedMap<String, String> f, String name) {
        String v = f.getFirst(name);
        return v == null ? "" : v.strip();
    }
}
