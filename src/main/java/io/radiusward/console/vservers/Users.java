/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Operators;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * The users of the RADIUS servers' writable SQL stores (ADR 0083), through their {@code /users} API: listed, read,
 * added, changed, deleted; every change in the audit log under "Users", never a password.
 */
@ApplicationScoped
public class Users {

    static final String AREA = "Users";

    /**
     * A store the console reaches: its id in the API, its name, the virtual servers that ask it; writable (SQL) or a
     * directory (read-only); for a directory, the writable store a user is blocked in ({@code blockIn}), or null.
     */
    public record Store(String id, String name, List<String> virtualServers, boolean writable, boolean directory,
            String blockIn) {

        public Store(String id, String name, List<String> virtualServers) {
            this(id, name, virtualServers, true, false, null);
        }

        public String virtualServersText() {
            return String.join(", ", virtualServers);
        }

        /** "13 virtual servers": their names are a click away. */
        public String askedByText() {
            return virtualServers.size() + (virtualServers.size() == 1 ? " virtual server" : " virtual servers");
        }

        /** Its users are read here, not changed: a directory. */
        public boolean readOnly() {
            return !writable;
        }
    }

    /** A directory's user, read-only, as the servers find it. */
    public record DirectoryUser(String name, String fullName, String principal, String dn, List<String> groups,
            boolean enabled) {

        public String groupsText() {
            return String.join(", ", groups);
        }
    }

    /** A directory's users found; {@code more} when it has more that match; {@code problem} when it cannot say. */
    public record Found(List<DirectoryUser> users, boolean more, String problem) {}

    public Found directory(String store, String q, int limit) {
        Answer a = send(() -> api.directory(store, q, limit));
        if (a.problem() != null) {
            return new Found(List.of(), false, a.problem());
        }
        if (a.status() != 200) {
            return new Found(List.of(), false, a.status() == 503 ? "The directory does not answer: " + a.error()
                    : "The RADIUS server answered " + a.status() + ": " + a.error());
        }
        JsonObject o = new JsonObject(a.body());
        List<DirectoryUser> out = new ArrayList<>();
        JsonArray list = o.getJsonArray("users", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            out.add(directoryUser(list.getJsonObject(i)));
        }
        return new Found(List.copyOf(out), o.getBoolean("more", false), null);
    }

    public Optional<DirectoryUser> directoryOne(String store, String name) {
        Answer a = send(() -> api.directoryOne(store, name));
        return a.problem() == null && a.status() == 200 ? Optional.of(directoryUser(new JsonObject(a.body())))
                : Optional.empty();
    }

    private static DirectoryUser directoryUser(JsonObject o) {
        String groups = o.getString("groups", "");
        return new DirectoryUser(o.getString("name"), o.getString("fullName", ""), o.getString("principal", ""),
                o.getString("dn", ""), groups.isBlank() ? List.of() : List.of(groups.split("\\s*,\\s*")),
                o.getBoolean("enabled", true));
    }

    /** Blocks directory user {@code u} here: a refusing entry in {@code in}, the store asked before the directory. */
    public Outcome block(Operators.Actor actor, Store directory, Store in, DirectoryUser u) {
        UserForm form = new UserForm(u.name(), u.fullName(), "", "certificate", "peap", "", false, true, "", "", "", "",
                "");
        Outcome o = written(send(() -> api.create(in.id(), form.json(false))), u.name());
        if (o.ok()) {
            record(actor, AuditEntry.Kind.SECURITY, directory, "user", u.name(), "Blocked " + directory.name()
                    + " user " + u.name() + " here (an entry refusing them in store " + in.name() + ")", Map.of());
        }
        return o;
    }

    public Outcome unblock(Operators.Actor actor, Store directory, Store in, String name, long version) {
        Outcome o = written(send(() -> api.delete(in.id(), name, Long.toString(version))), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.SECURITY, directory, "user", name, "Unblocked " + directory.name() + " user "
                    + name + " (its entry in store " + in.name() + " deleted)", Map.of());
        }
        return o;
    }

    /** A user as the API shows it; {@code password}: nt, bcrypt, cleartext, other or none, never a hash. */
    public record User(String name, String fullName, List<String> groups, String password, boolean disabled,
            String expiration, String loginTime, String simultaneousUse, String poolName, String replies,
            String otherChecks, Instant passwordSetAt, Instant created, Instant changed, long version, boolean device,
            String logsInWith) {

        public String groupsText() {
            return String.join(", ", groups);
        }

        /** How it logs in, in a word or two; what is out of the ordinary is said. */
        public String logsInShort() {
            return switch (password) {
                case "none" -> "certificate";
                case "bcrypt" -> "password (PAP only)";
                case "cleartext" -> "password, in cleartext";
                default -> "password";
            };
        }

        /** What its password works with, in words. */
        public String passwordText() {
            return switch (password) {
                case "nt" -> "works with PEAP, PAP and TACACS+ (NT hash)";
                case "bcrypt" -> "works with PAP, TTLS-PAP and TACACS+ only (bcrypt)";
                case "cleartext" -> "kept in cleartext (written by hand): a new one is kept as a hash";
                case "other" -> "another hash, written by hand";
                default -> "none: logs in with a certificate (EAP-TLS)";
            };
        }

        /** A device's name as people write a MAC address: {@code 00:1b:a9:44:20:7f}, whatever the store keeps. */
        public String macText() {
            return DeviceLog.shown(name);
        }

        /** Its last day has passed, whether it is disabled too or not. */
        public boolean expired() {
            return passed(expiration);
        }

        /** active, disabled, expired or expiring (within 14 days), as its badge says. */
        public String status() {
            if (disabled) {
                return "disabled";
            }
            if (!expiration.isEmpty() && expiration.matches("\\d{4}-\\d{2}-\\d{2}")) {
                java.time.LocalDate day = java.time.LocalDate.parse(expiration);
                java.time.LocalDate today = java.time.LocalDate.now(Times.zone());
                if (day.isBefore(today)) {
                    return "expired";
                }
                if (!day.isAfter(today.plusDays(14))) {
                    return "expiring";
                }
            }
            return "active";
        }

        public String statusTone() {
            return switch (status()) {
                case "active" -> "ok";
                case "expiring" -> "warn";
                default -> "bad";
            };
        }

        public String expirationText() {
            return dayText(expiration);
        }

        public String passwordSetText() {
            return passwordSetAt == null ? "" : Times.dayTime(passwordSetAt);
        }
    }

    /** A day as people read it ({@code 25 Jan 2027}); anything else as it is. */
    static String dayText(String day) {
        return day.matches("\\d{4}-\\d{2}-\\d{2}")
                ? java.time.LocalDate.parse(day).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy",
                        java.util.Locale.ENGLISH))
                : day;
    }

    /** The names of a list that a store has; {@code problem} when it could not be read: then nobody knows. */
    public record Existing(java.util.Set<String> names, String problem) {}

    /**
     * Which of {@code names} the store has: asked one by one, or the store read whole, whichever is fewer requests.
     * Devices are compared by their MAC address, as 12 hex digits, whatever notation the store keeps.
     */
    public Existing existing(String store, List<String> names, boolean devices) {
        java.util.Set<String> out = new java.util.HashSet<>();
        Listing l = list(store, "", "", devices ? "devices" : "people", 500, null);
        if (!devices && l.total() / 500 > names.size()) {
            Picked p = picked(store, names, false);
            p.users().forEach(u -> out.add(u.name()));
            return new Existing(out, p.problem());
        }
        while (true) {
            l.users().forEach(u -> out.add(devices && DeviceLog.hex(u.name()) != null ? DeviceLog.hex(u.name()) : u.name()));
            if (l.problem() != null || l.next() == null || l.users().isEmpty()) {
                return new Existing(out, l.problem());
            }
            l = list(store, "", "", devices ? "devices" : "people", 500, l.next());
        }
    }

    /** The shortest password an admin may type for someone; the servers generate 16 characters. */
    static final int SHORTEST = 8;

    /** Why a typed password is not taken, or {@code null}. */
    static String passwordProblem(String typed) {
        return typed.length() < SHORTEST ? "at least " + SHORTEST + " characters" : null;
    }

    /** What the servers say of a form's fields, with the fields as the pages call them. */
    static String said(Outcome o) {
        return String.join(" ", o.problems().stream().map(p -> (p.field().isEmpty() ? "" : label(p.field()) + ": ")
                + said(p) + ".").toList());
    }

    /** The servers take a session time in seconds; the page also as 8h or 90m. */
    static String said(VirtualServerForm.Problem p) {
        if (p.field().equals("sessionTimeout")) {
            return "a time such as 8h, 90m or 28800 (seconds)";
        }
        // the servers' item parser starts its message with the field's name in the API
        String said = p.message().startsWith(p.field() + ": ") ? p.message().substring(p.field().length() + 2) : p.message();
        if (p.field().equals("onlyWhen") && said.startsWith("expected ")) {
            return "each line compares an attribute with a value, such as NAS-Port-Type == Virtual";
        }
        return said;
    }

    private static String label(String field) {
        return switch (field) {
            case "fullName" -> "Full name";
            case "groups" -> "Groups";
            case "vlan" -> "VLAN";
            case "loginTime" -> "Allowed hours";
            case "simultaneousUse" -> "Devices at once";
            case "sessionTimeout" -> "Session time";
            case "poolName" -> "Address pool";
            case "onlyWhen" -> "Only when";
            case "expiration" -> "Expires";
            case "replies" -> "Sent on accept";
            case "password" -> "Password";
            default -> field;
        };
    }

    /** A date such as 2027-03-31 that is over in the viewer's zone. */
    static boolean passed(String day) {
        try {
            return !day.isEmpty() && java.time.LocalDate.parse(day).isBefore(java.time.LocalDate.now(Times.zone()));
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** A group as the API shows it. */
    public record Group(String name, String vlan, String loginTime, String simultaneousUse, String sessionTimeout,
            String poolName, String onlyWhen, String replies, String otherChecks, long members, long version) {

        /** Only named on users: nobody gave it a setting or saved it, so its members get nothing from it. */
        public boolean undefined() {
            return version == 0 && (vlan + loginTime + simultaneousUse + sessionTimeout + poolName + onlyWhen + replies
                    + otherChecks).isEmpty();
        }

        /** For a list to choose from: {@code staff · VLAN 120}. */
        public String choiceText() {
            return name + (vlan.isEmpty() ? " · no VLAN"
                    : " · VLAN " + vlan + (onlyWhen.isEmpty() ? "" : " on some logins"));
        }

        public String onlyWhenText() {
            return onlyWhen.replace("\n", ", ");
        }

        /** Its session time in words: {@code 8 h}, {@code 90 min}. */
        public String sessionText() {
            return GroupForm.duration(sessionTimeout);
        }

        /** Its rules in a few words, for the list. */
        public String rulesText() {
            List<String> out = new ArrayList<>();
            if (!loginTime.isEmpty()) {
                out.add(loginTime);
            }
            if (!simultaneousUse.isEmpty()) {
                out.add(simultaneousUse + (simultaneousUse.equals("1") ? " device" : " devices"));
            }
            if (!sessionTimeout.isEmpty()) {
                out.add(sessionText() + " sessions");
            }
            if (!onlyWhen.isEmpty()) {
                out.add("only when " + onlyWhen.replace("\n", ", "));
            }
            return String.join(" · ", out);
        }

        /** What it also sends, in a few words, for the list. */
        public String sendsText() {
            List<String> out = new ArrayList<>();
            if (!poolName.isEmpty()) {
                out.add("IP pool " + poolName);
            }
            if (!replies.isEmpty()) {
                out.add(replies.lines().count() + (replies.lines().count() == 1 ? " attribute" : " attributes"));
            }
            return String.join(" · ", out);
        }
    }

    /** The groups of a store; {@code problem} when they could not be read. */
    public record Groups(List<Group> groups, String problem) {}

    public Groups groupList(String store) {
        Answer a = send(() -> api.groupList(store));
        if (a.problem() != null) {
            return new Groups(List.of(), a.problem());
        }
        if (a.status() != 200) {
            return new Groups(List.of(), "The RADIUS server answered " + a.status() + ": " + a.error());
        }
        List<Group> out = new ArrayList<>();
        JsonArray list = new JsonObject(a.body()).getJsonArray("groups", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            out.add(group(list.getJsonObject(i)));
        }
        return new Groups(List.copyOf(out), null);
    }

    public Optional<Group> group(String store, String name) {
        Answer a = send(() -> api.group(store, name));
        return a.problem() == null && a.status() == 200 ? Optional.of(group(new JsonObject(a.body())))
                : Optional.empty();
    }

    static Group group(JsonObject o) {
        return new Group(o.getString("name"), o.getString("vlan", ""), o.getString("loginTime", ""),
                o.getString("simultaneousUse", ""), o.getString("sessionTimeout", ""), o.getString("poolName", ""),
                o.getString("onlyWhen", ""), o.getString("replies", ""), o.getString("otherChecks", ""),
                o.getLong("members", 0L), o.getLong("version", 0L));
    }

    public Outcome createGroup(Operators.Actor actor, Store store, GroupForm form) {
        Outcome o = written(send(() -> api.createGroup(store.id(), form.json())), form.name());
        if (o.ok()) {
            record(actor, AuditEntry.Kind.CHANGE, store, "group", form.name(), "Added group " + form.name()
                    + " to store " + store.name(), GroupForm.changes(null, form));
        }
        return o;
    }

    public Outcome replaceGroup(Operators.Actor actor, Store store, GroupForm before, GroupForm form, long version) {
        Outcome o = written(send(() -> api.replaceGroup(store.id(), form.name(), Long.toString(version), form.json())),
                form.name());
        if (o.ok()) {
            record(actor, AuditEntry.Kind.CHANGE, store, "group", form.name(), "Changed group " + form.name(),
                    GroupForm.changes(before, form));
        }
        return o;
    }

    public Outcome deleteGroup(Operators.Actor actor, Store store, String name, long version, long members) {
        Outcome o = written(send(() -> api.deleteGroup(store.id(), name, Long.toString(version))), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.DELETE, store, "group", name, "Deleted group " + name + " of store "
                    + store.name(), Map.of("members", members + " taken out of it"));
        }
        return o;
    }

    /** A page of users; {@code problem} when it could not be read. */
    public record Listing(List<User> users, long total, String next, String problem) {}

    /** What a write did: its new version and the password generated (once), or why it was refused. */
    public record Outcome(long version, String password, List<VirtualServerForm.Problem> problems, boolean conflict,
            String message, String name) {

        Outcome(long version, String password, List<VirtualServerForm.Problem> problems, boolean conflict,
                String message) {
            this(version, password, problems, conflict, message, null);
        }

        public boolean ok() {
            return version >= 0;
        }

        static Outcome failed(String message) {
            return new Outcome(-1, null, List.of(), false, message);
        }
    }

    @Inject
    @RestClient
    UsersApi api;

    @Inject
    AuditLog audit;

    @ConfigProperty(name = "radiusward.config.token")
    Optional<String> token;

    private static final String STORE_SILENT = "The store does not answer: ";

    /** Whether a write failed as the servers or the store did not answer: the next one would wait as long. */
    static boolean silent(Outcome o) {
        return Answer.silent(o.message()) || o.message() != null && o.message().startsWith(STORE_SILENT);
    }

    private Answer send(java.util.function.Supplier<Response> request) {
        return Answer.of(token, Answer.NO_CONFIG_TOKEN, request);
    }

    /** The writable stores; empty when none is, or they cannot be read ({@code problem} then says why). */
    public record Stores(List<Store> stores, String problem) {

        /** Those the console changes users in. */
        public List<Store> writable() {
            return stores.stream().filter(Store::writable).toList();
        }

        /** The writable store {@code id}, else the first one; {@code null} when none is writable. */
        Store chosen(String id) {
            return writable().stream().filter(s -> s.id().equals(id)).findFirst()
                    .orElse(writable().isEmpty() ? null : writable().getFirst());
        }

        public Store byId(String id) {
            return stores.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
        }
    }

    public Stores stores() {
        Answer a = send(() -> api.stores());
        if (a.problem() != null) {
            return new Stores(List.of(), a.problem());
        }
        if (a.status() == 404) {
            return new Stores(List.of(), "The RADIUS servers are from before users through the API (they need"
                    + " radiusward with ADR 0083).");
        }
        if (a.status() != 200) {
            return new Stores(List.of(), "The RADIUS server answered " + a.status() + ".");
        }
        List<Store> out = new ArrayList<>();
        JsonArray list = new JsonObject(a.body()).getJsonArray("stores", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            JsonObject s = list.getJsonObject(i);
            List<String> vs = new ArrayList<>();
            s.getJsonArray("virtualServers", new JsonArray()).forEach(v -> vs.add(String.valueOf(v)));
            out.add(new Store(s.getString("id"), s.getString("name"), List.copyOf(vs), s.getBoolean("writable", true),
                    s.getBoolean("directory", false), s.getString("blockIn")));
        }
        return new Stores(List.copyOf(out), null);
    }

    public Listing list(String store, String q, String group, int limit, String after) {
        return list(store, q, group, "people", limit, after);
    }

    /** {@code kind}: people, devices, or empty for both. */
    public Listing list(String store, String q, String group, String kind, int limit, String after) {
        return list(store, q, group, kind, limit, after, true);
    }

    /** As {@link #list} of people, without how many there are: counting a large store takes longer than a page of it. */
    public Listing uncounted(String store, String q, String group, int limit, String after) {
        return uncounted(store, q, group, "people", limit, after);
    }

    public Listing uncounted(String store, String q, String group, String kind, int limit, String after) {
        return list(store, q, group, kind, limit, after, false);
    }

    private Listing list(String store, String q, String group, String kind, int limit, String after, boolean counted) {
        Answer a = send(() -> api.list(store, q, group, kind, limit, after, counted ? null : "false"));
        if (a.problem() != null) {
            return new Listing(List.of(), 0, null, a.problem());
        }
        if (a.status() == 503) {
            return new Listing(List.of(), 0, null, "The store " + store + " does not answer: " + a.error());
        }
        if (a.status() != 200) {
            return new Listing(List.of(), 0, null, "The RADIUS server answered " + a.status() + ": " + a.error());
        }
        JsonObject o = new JsonObject(a.body());
        List<User> out = new ArrayList<>();
        JsonArray list = o.getJsonArray("users", new JsonArray());
        for (int i = 0; i < list.size(); i++) {
            out.add(user(list.getJsonObject(i)));
        }
        return new Listing(List.copyOf(out), o.getLong("total", 0L), o.getString("next"), null);
    }

    /**
     * A store's people read whole for the quick filters, {@link #MOST} at most; {@code more}: it has more, {@code total}
     * in all. {@code problem}: why none could be read.
     */
    public record Everyone(List<User> users, boolean more, long total, String problem) {

        static final Everyone NONE = new Everyone(List.of(), false, 0, null);

        /** The first page of them. */
        Listing first(int size) {
            boolean next = more || users.size() > size;
            List<User> page = users.subList(0, Math.min(size, users.size()));
            return new Listing(page, total, next && !page.isEmpty() ? page.getLast().name() : null, problem);
        }
    }

    static final int MOST = 2000;

    public Everyone everyone(String store, String q, String group) {
        return everyone(store, q, group, "people");
    }

    public Everyone everyone(String store, String q, String group, String kind) {
        Listing first = list(store, q, group, kind, 500, null);
        List<User> out = new ArrayList<>(first.users());
        String after = first.next();
        while (after != null && out.size() < MOST) {
            Listing l = uncounted(store, q, group, kind, 500, after);
            if (l.problem() != null) { // a part of them would look like all of them
                return new Everyone(List.of(), false, 0, l.problem());
            }
            out.addAll(l.users());
            after = l.users().isEmpty() ? null : l.next();
        }
        return new Everyone(List.copyOf(out), after != null, first.total(), first.problem());
    }

    /**
     * Why {@code name} was not found, for the page that was to change it: gone, or nobody could say, as the servers or
     * the store do not answer. {@code what}: user, device or group; {@code store} {@code null}: none was found either.
     */
    String missing(Store store, String what, String name) {
        String gone = "No " + what + " " + name + " any more.";
        if (store == null) {
            String problem = stores().problem();
            return problem != null ? problem : gone;
        }
        Answer a = send(() -> what.equals("group") ? api.group(store.id(), name) : api.get(store.id(), name));
        return a.problem() != null ? a.problem() : a.status() == 404 || a.status() == 200 ? gone : written(a, name).message();
    }

    public Optional<User> one(String store, String name) {
        Answer a = send(() -> api.get(store, name));
        return a.problem() == null && a.status() == 200 ? Optional.of(user(new JsonObject(a.body()))) : Optional.empty();
    }

    /** Those ticked in a list as they are now, the names no longer there, or why they cannot be read. */
    record Picked(List<User> users, List<String> gone, String problem) {}

    /** {@code names} in {@code store}: its devices or its people, never the other kind. */
    Picked picked(String store, java.util.Collection<String> names, boolean devices) {
        List<User> found = new ArrayList<>();
        List<String> gone = new ArrayList<>();
        for (String n : names) {
            Answer a = send(() -> api.get(store, n));
            if (a.problem() != null || a.status() != 200 && a.status() != 404) {
                return new Picked(List.of(), List.of(), a.problem() != null ? a.problem() : written(a, n).message());
            }
            User u = a.status() == 200 ? user(new JsonObject(a.body())) : null;
            if (u != null && u.device() == devices) {
                found.add(u);
            } else {
                gone.add(n);
            }
        }
        return new Picked(List.copyOf(found), List.copyOf(gone), null);
    }

    public List<String> groups(String store) {
        Answer a = send(() -> api.groups(store));
        if (a.problem() != null || a.status() != 200) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        new JsonObject(a.body()).getJsonArray("groups", new JsonArray()).forEach(g -> out.add(String.valueOf(g)));
        return List.copyOf(out);
    }

    static User user(JsonObject o) {
        String groups = o.getString("groups", "");
        return new User(o.getString("name"), o.getString("fullName", ""),
                groups.isBlank() ? List.of() : List.of(groups.split("\\s*,\\s*")), o.getString("password", "none"),
                o.getBoolean("disabled", false), o.getString("expiration", ""), o.getString("loginTime", ""),
                o.getString("simultaneousUse", ""), o.getString("poolName", ""), o.getString("replies", ""),
                o.getString("otherChecks", ""), instant(o.getString("passwordSetAt")), instant(o.getString("created")),
                instant(o.getString("changed")), o.getLong("version", 0L), o.getBoolean("device", false),
                o.getString("logsInWith", "password"));
    }

    private static Instant instant(String s) {
        return s == null ? null : Instant.parse(s);
    }

    /** Adds {@code form}'s user; in the audit log as added, with what it got. */
    public Outcome create(Operators.Actor actor, Store store, UserForm form) {
        Outcome o = written(send(() -> api.create(store.id(), form.json(true))), form.name());
        if (o.ok()) {
            // as the server keeps it: a device's MAC in the store's form, whatever was typed
            String name = o.name() != null ? o.name() : form.name();
            boolean device = form.logsInWith().equals("mac");
            record(actor, AuditEntry.Kind.CHANGE, store, device ? "device" : "user", name, "Added "
                    + (device ? "device " : "user ") + name + (device && !form.fullName().isEmpty() ? " ("
                            + form.fullName() + ")" : "") + " to store " + store.name(),
                    withPassword(UserForm.changes(null, form), form, true));
        }
        return o;
    }

    /** Changes the user as read at {@code version}; {@code newPassword}: Reset password, else the one it has stays. */
    public Outcome replace(Operators.Actor actor, Store store, UserForm before, UserForm form, long version,
            boolean newPassword, String sentence) {
        Outcome o = written(send(() -> api.replace(store.id(), form.name(), Long.toString(version),
                form.json(newPassword))), form.name());
        if (o.ok()) {
            Map<String, String> details = withPassword(UserForm.changes(before, form), form, newPassword);
            record(actor, form.disabled() != before.disabled() ? AuditEntry.Kind.SECURITY : AuditEntry.Kind.CHANGE,
                    store, form.logsInWith().equals("mac") ? "device" : "user", form.name(), sentence, details);
        }
        return o;
    }

    public Outcome delete(Operators.Actor actor, Store store, String name, long version) {
        return delete(actor, store, name, version, false);
    }

    public Outcome delete(Operators.Actor actor, Store store, String name, long version, boolean device) {
        Outcome o = written(send(() -> api.delete(store.id(), name, Long.toString(version))), name);
        if (o.ok()) {
            record(actor, AuditEntry.Kind.DELETE, store, device ? "device" : "user", name, "Deleted "
                    + (device ? "device " : "user ") + name + " of store " + store.name(), Map.of());
        }
        return o;
    }

    private static Map<String, String> withPassword(Map<String, String> details, UserForm form, boolean newPassword) {
        Map<String, String> out = new java.util.LinkedHashMap<>(details);
        if (newPassword && form.logsInWith().equals("password")) {
            out.put("password", (form.generate() || form.password().isEmpty() ? "generated" : "typed") + ", works with "
                    + (form.passwordWorksWith().equals("pap") ? "PAP, TTLS-PAP and TACACS+ only (bcrypt)" : "PEAP, PAP and TACACS+ (NT hash)"));
        }
        return out;
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, Store store, String name, String sentence,
            Map<String, String> details) {
        record(actor, kind, store, "user", name, sentence, details);
    }

    private void record(Operators.Actor actor, AuditEntry.Kind kind, Store store, String type, String name,
            String sentence, Map<String, String> details) {
        audit.record(new AuditEntry(Instant.now(), actor.name(), actor.address(), kind, AREA, type, name,
                store.virtualServers().isEmpty() ? null : store.virtualServers().getFirst(), sentence, details));
    }

    private static Outcome written(Answer a, String name) {
        if (a.problem() != null) {
            return Outcome.failed(a.problemOfChange());
        }
        int status = a.status();
        if (status >= 200 && status < 300) {
            if (a.body().isBlank()) {
                return new Outcome(0, null, List.of(), false, null); // 204: deleted
            }
            JsonObject o = new JsonObject(a.body());
            return new Outcome(o.getLong("version", 0L), o.getString("password"), List.of(), false, null,
                    o.getString("name"));
        }
        if (status == 422) {
            List<VirtualServerForm.Problem> out = new ArrayList<>();
            try {
                JsonArray list = new JsonArray(a.body());
                for (int i = 0; i < list.size(); i++) {
                    JsonObject p = list.getJsonObject(i);
                    out.add(new VirtualServerForm.Problem(p.getString("field", ""),
                            ServerWords.plain(p.getString("message", ""))));
                }
            } catch (RuntimeException e) {
                out.add(new VirtualServerForm.Problem("", "The RADIUS server refused it."));
            }
            return new Outcome(-1, null, List.copyOf(out), false, null);
        }
        String error = a.error();
        return switch (status) {
            case 412 -> new Outcome(-1, null, List.of(), true, "Someone changed " + name + " while you were editing it."
                    + " Your changes were not saved: open it again to see theirs.");
            case 409 -> Outcome.failed("A user " + name + " exists already.");
            case 404 -> Outcome.failed("No user " + name + " any more.");
            case 503 -> Outcome.failed(STORE_SILENT + error);
            default -> Outcome.failed("The RADIUS server answered " + status + (error.isEmpty() ? "." : ": " + error));
        };
    }
}
