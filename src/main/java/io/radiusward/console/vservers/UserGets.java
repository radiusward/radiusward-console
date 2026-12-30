/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a user gets at login and where each part comes from, merged as the RADIUS servers do it: the user's own
 * attributes, then its groups' in order, where the first value of an attribute wins and {@code +=} always adds; the
 * first limit of devices. Every address pool named is tried, a later one only for another kind of address, and the hours of the user and of every group must all hold. A
 * group with conditions ("only when") may not apply, so it never hides what a later group gives.
 */
public record UserGets(List<Line> lines, List<String> unknownGroups, List<String> pools) {

    private static final Pattern ITEM = Pattern.compile("(?s)\\s*+([\\w.-]++)\\s*+(:=|\\+=|=)(.*)");
    private static final String VLAN = "tunnel-private-group-id";
    private static final String OWN = "their own";

    /** One thing it gets, and whose it is: "their own", "from group staff" or empty. */
    public record Line(String text, String source, boolean vlan, boolean sometimes, String why) {

        /** {@code why}: while the lines are gathered, the attribute it is of; then why this value won, or empty. */
        public Line {
            why = why == null ? "" : why;
        }

        Line(String text, String source, boolean vlan, boolean sometimes) {
            this(text, source, vlan, sometimes, "");
        }

        private String group() {
            return source.startsWith(FROM) && !sometimes ? source.substring(FROM.length()) : null;
        }
    }

    private static final String FROM = "from group ";
    private static final String DEVICES = "simultaneous-use";

    /** What each member of {@code g} gets from it, on the logins it applies to. */
    static UserGets ofGroup(Users.Group g) {
        Users.Group always = new Users.Group(g.name(), g.vlan(), g.loginTime(), g.simultaneousUse(), g.sessionTimeout(),
                g.poolName(), "", g.replies(), g.otherChecks(), g.members(), g.version());
        UserGets gets = of(List.of(g.name()), "", "", "", "", List.of(always));
        return new UserGets(gets.lines().stream().map(l -> new Line(l.text(), "", l.vlan(), false)).toList(),
                gets.unknownGroups(), gets.pools());
    }

    static UserGets of(UserForm f, List<Users.Group> all) {
        return of(f.groupList(), f.loginTime(), f.simultaneousUse(), f.poolName(), f.replies(), all);
    }

    static UserGets of(Users.User u, List<Users.Group> all) {
        return of(u.groups(), u.loginTime(), u.simultaneousUse(), u.poolName(), u.replies(), all);
    }

    private static UserGets of(List<String> names, String loginTime, String devices, String pool, String replies,
            List<Users.Group> all) {
        List<Line> vlans = new ArrayList<>();
        List<Line> hours = new ArrayList<>();
        List<Line> limits = new ArrayList<>();
        List<Line> pools = new ArrayList<>();
        List<Line> sent = new ArrayList<>();
        List<String> named = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        Set<String> taken = new HashSet<>();
        Map<String, List<String>> lost = new HashMap<>();
        List<String> noVlan = new ArrayList<>();
        add(replies, OWN, false, taken, lost, vlans, sent);
        if (!loginTime.isEmpty()) {
            hours.add(new Line(hoursText(loginTime), OWN, false, false));
        }
        boolean limited = !devices.isEmpty();
        if (limited) {
            limits.add(new Line(devicesText(devices), OWN, false, false, DEVICES));
        }
        if (!pool.isEmpty()) {
            named.add(pool);
            pools.add(new Line("Address from pool " + pool, OWN, false, false));
        }
        for (String name : names) {
            Users.Group g = all.stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            if (g == null || g.undefined()) {
                unknown.add(name);
                continue;
            }
            boolean sometimes = !g.onlyWhen().isEmpty();
            String from = "from group " + name + (sometimes ? ", only when " + g.onlyWhen().replace("\n", ", ") : "");
            StringBuilder items = new StringBuilder();
            if (!g.vlan().isEmpty()) {
                items.append("Tunnel-Private-Group-Id = ").append(g.vlan()).append('\n');
            }
            if (!g.sessionTimeout().isEmpty()) {
                items.append("Session-Timeout = ").append(g.sessionTimeout()).append('\n');
            }
            int before = vlans.size();
            boolean hadVlan = taken.contains(VLAN);
            add(items + g.replies(), from, sometimes, taken, lost, vlans, sent);
            if (!hadVlan && vlans.size() == before) {
                noVlan.add(name);
            }
            if (!g.loginTime().isEmpty()) {
                hours.add(new Line(hoursText(g.loginTime()), from, false, sometimes));
            }
            if (!limited && !g.simultaneousUse().isEmpty()) {
                limits.add(new Line(devicesText(g.simultaneousUse()), from, false, sometimes, DEVICES));
                limited = !sometimes;
            } else if (!g.simultaneousUse().isEmpty()) {
                lost.computeIfAbsent(DEVICES, k -> new ArrayList<>()).add(name + " sets " + devicesText(g.simultaneousUse()));
            }
            if (!g.poolName().isEmpty()) {
                named.add(g.poolName());
                // every pool named is tried; one whose kind of address was given already gives nothing more
                boolean first = pools.stream().allMatch(Line::sometimes);
                pools.add(new Line("Address from pool " + g.poolName() + (first ? ""
                        : ", if it gives another kind (such as IPv6)"), from, false, sometimes));
            }
        }
        if (vlans.isEmpty()) {
            vlans.add(new Line("No VLAN sent: the port's or the SSID's own", "", false, false));
        }
        if (hours.isEmpty()) {
            hours.add(new Line("At any hour", "", false, false));
        }
        List<Line> out = new ArrayList<>(vlans);
        out.addAll(hours);
        out.addAll(limits);
        out.addAll(pools);
        out.addAll(sent);
        return new UserGets(out.stream().map(l -> new Line(l.text(), l.source(), l.vlan(), l.sometimes(),
                why(l, lost.getOrDefault(l.why(), List.of()), noVlan))).toList(), List.copyOf(unknown), List.copyOf(named));
    }

    /** Why {@code l} is the value sent: what it hides, and which groups before it send no VLAN. */
    private static String why(Line l, List<String> hidden, List<String> noVlan) {
        if (l.sometimes() || l.source().isEmpty()) {
            return "";
        }
        List<String> out = new ArrayList<>();
        if (l.vlan() && l.group() != null && !noVlan.isEmpty()) {
            out.add(String.join(", ", noVlan) + (noVlan.size() == 1 ? " comes before it but sets no VLAN"
                    : " come before it but set no VLAN"));
        }
        if (!hidden.isEmpty()) {
            out.add((l.group() == null ? "the user's own value comes before any group's" : l.group() + " comes first")
                    + "; not used: " + String.join(", ", hidden));
        }
        return String.join("; ", out);
    }

    /** Reply items of one owner, those a value before them does not hide. */
    private static void add(String replies, String from, boolean sometimes, Set<String> taken,
            Map<String, List<String>> lost, List<Line> vlans, List<Line> sent) {
        Set<String> mine = new HashSet<>();
        for (String line : replies.split("\n")) {
            Matcher m = ITEM.matcher(line);
            if (!m.matches()) {
                continue;
            }
            String attribute = m.group(1).toLowerCase(Locale.ROOT);
            boolean hidden = !from.equals(OWN) && !m.group(2).equals("+=")
                    && (taken.contains(attribute) || mine.contains(attribute));
            if (hidden) {
                if (!mine.contains(attribute) && !attribute.equals("tunnel-type") && !attribute.equals("tunnel-medium-type")) {
                    String value = m.group(3).strip().replaceAll("^\"(.*)\"$", "$1");
                    lost.computeIfAbsent(attribute, k -> new ArrayList<>()).add(from.substring(FROM.length()).replaceFirst(
                            ",.*", "") + " sets " + (attribute.equals(VLAN) ? "VLAN " + value
                                    : attribute.equals("session-timeout") ? GroupForm.duration(value) : value));
                }
                continue;
            }
            mine.add(attribute);
            String value = m.group(3).strip().replaceAll("^\"(.*)\"$", "$1");
            if (attribute.equals(VLAN)) {
                vlans.add(new Line("VLAN " + value, from, true, sometimes, attribute));
            } else if (attribute.equals("session-timeout")) {
                sent.add(new Line("Logs in again after " + GroupForm.duration(value), from, false, sometimes, attribute));
            } else if (!attribute.equals("tunnel-type") && !attribute.equals("tunnel-medium-type")) {
                sent.add(new Line(m.group(1) + " = " + value, from, false, sometimes, m.group(2).equals("+=") ? "" : attribute));
            }
        }
        if (!sometimes) {
            taken.addAll(mine);
        }
    }

    /** The VLAN for the list: "VLAN 120", "VLAN 30 on some logins", or empty. */
    public String vlanText() {
        return lines.stream().filter(l -> l.vlan() && !l.sometimes()).findFirst().map(Line::text)
                .orElse(lines.stream().filter(Line::vlan).findFirst().map(l -> l.text() + " on some logins").orElse(""));
    }

    private static String devicesText(String n) {
        return n.equals("1") ? "1 device at once" : n + " devices at once";
    }

    private static final Pattern WINDOW = Pattern.compile("([A-Za-z-]+?)(?:(\\d\\d)(\\d\\d)-(\\d\\d)(\\d\\d))?");

    /** {@code Wk0800-1800} as "Weekdays 08:00 to 18:00"; as written when it is anything less plain. */
    static String hoursText(String loginTime) {
        List<String> out = new ArrayList<>();
        for (String entry : loginTime.split("[,|]")) {
            Matcher m = WINDOW.matcher(entry.strip());
            String days = m.matches() ? days(m.group(1)) : null;
            if (days == null) {
                return loginTime;
            }
            out.add(days + (m.group(2) == null ? " all day"
                    : " " + m.group(2) + ":" + m.group(3) + " to " + m.group(4) + ":" + m.group(5)));
        }
        return String.join(", ", out);
    }

    private static String days(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.equals("wk")) {
            return "Weekdays";
        }
        if (t.equals("al") || t.equals("any")) {
            return "Every day";
        }
        StringBuilder out = new StringBuilder();
        int at = 0;
        while (at < t.length()) {
            String day = at + 2 > t.length() ? null : day(t.substring(at, at + 2));
            if (day == null) {
                return null;
            }
            out.append(out.isEmpty() ? "" : ", ").append(day);
            at += 2;
            if (at < t.length() && t.charAt(at) == '-') {
                String last = at + 3 > t.length() ? null : day(t.substring(at + 1, at + 3));
                if (last == null) {
                    return null;
                }
                out.append(" to ").append(last);
                at += 3;
            }
        }
        return out.isEmpty() ? null : out.toString();
    }

    private static String day(String two) {
        return switch (two) {
            case "mo" -> "Mon";
            case "tu" -> "Tue";
            case "we" -> "Wed";
            case "th" -> "Thu";
            case "fr" -> "Fri";
            case "sa" -> "Sat";
            case "su" -> "Sun";
            default -> null;
        };
    }
}
