/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The Authentication form of a virtual server (VS5b): whether it decides logins with default's settings or its own,
 * and its own identity stores in order (a users file, an SQL database or an LDAP directory, each with the login
 * methods it answers), EAP, one-time codes and the reject delay. Its own {@code auth.*} keys this form does not show
 * (rules, pools, counters, …) are kept; going back to default's removes every one. A store's password is a secret
 * (sealed by the servers, never read back): left empty, the one it has is kept.
 */
public record AuthForm(boolean own, List<Store> stores, List<String> eapMethods, String eapCertificate, String eapKey,
        String eapCa, String totpMode, String totpDigits, String rejectDelay, Revocation eapRevocation) {

    /** How users' certificates are checked for revocation in EAP-TLS ({@code auth.eap.tls.*}). */
    public record Revocation(String mode, String ocspUrl, String crl, boolean softFail) {

        public static final Revocation NONE = new Revocation("", "", "", false);

        public Revocation {
            mode = VirtualServerForm.revocation(mode);
            ocspUrl = mode.equals("ocsp") ? Texts.strip(ocspUrl) : "";
            crl = mode.equals("crl") ? Texts.strip(crl) : "";
            softFail = !mode.isEmpty() && softFail;
        }

        static Revocation of(Map<String, String> settings) {
            return new Revocation(settings.get("auth.eap.tls.revocation"), settings.get("auth.eap.tls.ocsp.url"),
                    settings.get("auth.eap.tls.crl"), "true".equals(settings.get("auth.eap.tls.revocation.soft.fail")));
        }
    }

    /** As above, without revocation checked. */
    public AuthForm(boolean own, List<Store> stores, List<String> eapMethods, String eapCertificate, String eapKey,
            String eapCa, String totpMode, String totpDigits, String rejectDelay) {
        this(own, stores, eapMethods, eapCertificate, eapKey, eapCa, totpMode, totpDigits, rejectDelay, Revocation.NONE);
    }

    public AuthForm {
        eapRevocation = eapRevocation == null ? Revocation.NONE : eapRevocation;
        stores = stores == null ? List.of() : List.copyOf(stores);
        eapMethods = eapMethods == null ? List.of() : List.copyOf(eapMethods);
        eapCertificate = Texts.strip(eapCertificate);
        eapKey = Texts.strip(eapKey);
        eapCa = Texts.strip(eapCa);
        totpMode = Texts.strip(totpMode);
        totpDigits = Texts.strip(totpDigits);
        rejectDelay = Texts.strip(rejectDelay);
    }

    static final Pattern STORE_NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,30}");

    /** The EAP methods the form offers, in the order they are offered to devices. */
    public static final List<String> EAP = List.of("tls", "peap", "ttls", "teap", "md5");

    /** The EAP methods that need the servers' certificate. */
    static final Set<String> EAP_TLS = Set.of("tls", "peap", "ttls", "teap");

    public static final List<String> REJECT_DELAYS = List.of("0s", "1s", "2s", "5s");

    /** The store types the form offers and the secret each has. */
    static final Map<String, String> SECRET_OF = Map.of("sql", "password", "ldap", "bind.password");

    /** A store's settings this form shows (without {@code auth.store.<name>.}); others of the store are kept. */
    static final List<String> STORE_KEYS =
            List.of("type", "path", "url", "user", "bind.dn", "base.dn", "user.filter", "chap", "mschap");

    /** One identity store; {@code password}: a new one to seal, empty to keep the one it has. */
    public record Store(String name, String type, String path, String url, String user, String password, String bindDn,
            String baseDn, String userFilter, boolean chap, boolean mschap, boolean hasPassword) {

        /** What its type needs, each problem's field after {@code at}. */
        private void check(List<VirtualServerForm.Problem> problems, String at) {
            switch (type) {
                case "file" -> {
                    if (path.isEmpty()) {
                        problems.add(new VirtualServerForm.Problem(at + "path", "required: the full path of its users file"
                                + " on the RADIUS servers"));
                    }
                }
                case "sql" -> {
                    if (!url.startsWith("jdbc:")) {
                        problems.add(new VirtualServerForm.Problem(at + "url", "a JDBC URL, such as"
                                + " jdbc:postgresql://db/radius"));
                    }
                    checkPassword(problems, at, user, "the database user's password");
                }
                case "ldap" -> {
                    if (!url.startsWith("ldap://") && !url.startsWith("ldaps://")) {
                        problems.add(new VirtualServerForm.Problem(at + "url", "ldaps://host, or ldap:// on a trusted"
                                + " network"));
                    }
                    if (baseDn.isEmpty()) {
                        problems.add(new VirtualServerForm.Problem(at + "baseDn", "where its users are, such as"
                                + " DC=corp,DC=example"));
                    }
                    checkPassword(problems, at, bindDn, "the service account's password");
                }
                default -> problems.add(new VirtualServerForm.Problem(at + "type", "a users file, SQL or LDAP"));
            }
        }

        /** The password of the {@code account} it signs in with: typed now, or kept from before. */
        private void checkPassword(List<VirtualServerForm.Problem> problems, String at, String account, String whose) {
            if (!account.isEmpty() && password.isEmpty() && !hasPassword) {
                problems.add(new VirtualServerForm.Problem(at + "password", whose));
            }
        }

        public Store {
            name = Texts.strip(name);
            type = Texts.strip(type).isEmpty() ? "file" : Texts.strip(type);
            path = Texts.strip(path);
            url = Texts.strip(url);
            user = Texts.strip(user);
            password = password == null ? "" : password;
            bindDn = Texts.strip(bindDn);
            baseDn = Texts.strip(baseDn);
            userFilter = Texts.strip(userFilter);
        }

        /** Its settings as the servers read them, without {@code auth.store.<name>.}: those of its type only. */
        Map<String, String> settings() {
            Map<String, String> out = new LinkedHashMap<>();
            out.put("type", type);
            switch (type) {
                case "file" -> out.put("path", path);
                case "sql" -> {
                    out.put("url", url);
                    if (!user.isEmpty()) {
                        out.put("user", user);
                    }
                }
                case "ldap" -> {
                    out.put("url", url);
                    out.put("base.dn", baseDn);
                    if (!bindDn.isEmpty()) {
                        out.put("bind.dn", bindDn);
                    }
                    if (!userFilter.isEmpty()) {
                        out.put("user.filter", userFilter);
                    }
                }
                default -> { }
            }
            return out;
        }

        /** Its password as typed, under the key its type reads; empty when none was typed (the sealed one is used). */
        Map<String, String> typedSecrets() {
            String key = SECRET_OF.get(type);
            return key == null || password.isEmpty() ? Map.of() : Map.of(key, password);
        }

        boolean blank() {
            return name.isEmpty() && path.isEmpty() && url.isEmpty();
        }

        /** Its secret's key, {@code auth.store.<name>.password} or {@code .bind.password}; {@code null} for a file. */
        String secretKey() {
            String s = SECRET_OF.get(type);
            return s == null ? null : "auth.store." + name + "." + s;
        }
    }

    /** The form of a virtual server's settings and the names of its secrets. */
    static AuthForm of(Map<String, String> settings, Set<String> secrets) {
        boolean own = settings.keySet().stream().anyMatch(k -> k.startsWith("auth.") && !k.equals("auth.port"))
                || secrets.stream().anyMatch(k -> k.startsWith("auth."));
        List<Store> stores = new ArrayList<>();
        for (String name : list(settings.get("auth.stores"))) {
            String p = "auth.store." + name + ".";
            String type = settings.getOrDefault(p + "type", "file");
            stores.add(new Store(name, type, settings.get(p + "path"), settings.get(p + "url"), settings.get(p + "user"),
                    "", settings.get(p + "bind.dn"), settings.get(p + "base.dn"), settings.get(p + "user.filter"),
                    "true".equals(settings.get(p + "chap")), "true".equals(settings.get(p + "mschap")),
                    SECRET_OF.containsKey(type) && secrets.contains(p + SECRET_OF.get(type))));
        }
        List<String> eap = list(settings.getOrDefault("auth.eap.methods", "md5"));
        return new AuthForm(own, stores, eap, Texts.strip(settings.get("auth.eap.tls.certificate")),
                Texts.strip(settings.get("auth.eap.tls.key")), Texts.strip(settings.get("auth.eap.tls.ca")),
                settings.getOrDefault("auth.totp.mode", "challenge"), settings.getOrDefault("auth.totp.digits", "6"),
                settings.getOrDefault("auth.reject.delay", "1s"), Revocation.of(settings));
    }

    /**
     * Settings of its own to start from, for a virtual server that had default's: default's as the servers report
     * them ({@code d}: stores by name and type with their login methods, EAP, codes, reject delay), or one users file
     * when they report none. Paths, URLs and passwords are not reported: the admin fills them in.
     */
    AuthForm startingOwn(VirtualServers.Auth d) {
        if (own) {
            return this;
        }
        if (d == null || !d.detailed() || d.stores().isEmpty()) {
            return new AuthForm(true, List.of(new Store("users", "file", "", "", "", "", "", "", "", false, false,
                    false)), eapMethods, eapCertificate, eapKey, eapCa, totpMode, totpDigits, rejectDelay);
        }
        List<Store> stores = d.stores().stream()
                .map(s -> new Store(s.name(), SECRET_OF.containsKey(s.type()) || s.type().equals("file") ? s.type()
                        : "file", s.path(), "", "", "", "", "", "", s.chap(), s.mschap(), false))
                .toList();
        List<String> eap = d.eap() == null ? List.of("md5")
                : d.eap().methods().stream().filter(EAP::contains).toList();
        long ms = d.rejectDelayMillis();
        String delay = ms < 0 ? "1s" : ms % 1000 == 0 ? ms / 1000 + "s" : "1s";
        return new AuthForm(true, stores, eap.isEmpty() ? List.of("md5") : eap, "", "", "",
                d.totpMode().isEmpty() ? "challenge" : d.totpMode(),
                d.totpDigits() == 8 ? "8" : "6", REJECT_DELAYS.contains(delay) ? delay : "1s");
    }

    private static List<String> list(String s) {
        List<String> out = new ArrayList<>();
        if (s != null) {
            for (String part : s.split(",")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    /** The stores that count: the rows with something in them. */
    List<Store> filled() {
        return stores.stream().filter(s -> !s.blank()).toList();
    }

    /** What the form can say is wrong before asking a server; the field names are the form's. */
    List<VirtualServerForm.Problem> check() {
        List<VirtualServerForm.Problem> problems = new ArrayList<>();
        if (!own) {
            return problems;
        }
        if (filled().isEmpty()) {
            problems.add(new VirtualServerForm.Problem("stores", "at least one identity store: without one every"
                    + " login is rejected"));
        }
        Set<String> names = new TreeSet<>();
        for (int i = 0; i < stores.size(); i++) {
            Store s = stores.get(i);
            if (s.blank()) {
                continue;
            }
            String at = "store" + i + ".";
            if (!STORE_NAME.matcher(s.name()).matches()) {
                problems.add(new VirtualServerForm.Problem(at + "name", "lowercase letters, digits, - and _, at most 31"));
            } else if (!names.add(s.name())) {
                problems.add(new VirtualServerForm.Problem(at + "name", "two stores with the same name"));
            }
            s.check(problems, at);
        }
        checkEap(problems);
        return problems;
    }

    /** The EAP methods, and the certificate, CA and revocation they need. */
    private void checkEap(List<VirtualServerForm.Problem> problems) {
        if (eapMethods.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eap", "at least one EAP method; MD5 is the servers' default"));
        }
        if (eapMethods.stream().anyMatch(EAP_TLS::contains) && eapCertificate.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eapCertificate", "TLS, PEAP, TTLS and TEAP need a server"
                    + " certificate: one of Certificates, or a file on every RADIUS server"));
        } else if (VirtualServerForm.file(eapCertificate) && eapKey.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eapKey", "the key file of that certificate"));
        }
        if (!eapRevocation.mode().isEmpty() && eapCa.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eapRevocation", "checking revocation needs the CA of users'"
                    + " certificates"));
        } else if (eapRevocation.mode().equals("crl") && eapRevocation.crl().isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eapCrl", "the CRL files: full paths on every RADIUS server,"
                    + " comma-separated"));
        }
        if (eapMethods.contains("tls") && eapCa.isEmpty()) {
            problems.add(new VirtualServerForm.Problem("eapCa", "EAP-TLS needs the CA users' certificates are signed"
                    + " by"));
        }
    }

    /**
     * The value of "default's" in the EAP pickers: {@code default} for default's EAP certificate, {@code default:radsec}
     * or {@code default:tacacs} for the one default shows on those; replaced by its own before anything is checked.
     */
    static final String DEFAULTS = "default";

    /** The context a "default's" value names ({@code eap} for {@code default}); {@code null} for another value. */
    static String defaultsUse(String value) {
        return value.equals(DEFAULTS) ? "eap" : value.startsWith(DEFAULTS + ":") ? value.substring(DEFAULTS.length() + 1)
                : null;
    }

    /**
     * This form with "default's" resolved: the certificate and CA of default's context as the servers loaded them — a
     * stored one by its name, files by their paths, the key's included — or none when default has none.
     */
    AuthForm withDefaults(CertificatePage page) {
        String certificate = eapCertificate;
        String key = eapKey;
        String ca = eapCa;
        String use = defaultsUse(certificate);
        if (use != null) {
            LoadedServer.Context d = page == null ? null : CertificatePage.defaults(page, use);
            certificate = d == null ? "" : d.certificate();
            key = d == null || certificate.startsWith("db:") ? "" : d.key();
        }
        use = defaultsUse(ca);
        if (use != null) {
            LoadedServer.Context d = page == null ? null : CertificatePage.defaults(page, use);
            ca = d == null || d.ca() == null ? "" : d.ca();
        }
        return new AuthForm(own, stores, eapMethods, certificate, key, ca, totpMode, totpDigits, rejectDelay,
                eapRevocation);
    }

    /** What the certificate picker shows: none, {@code db:<name>}, or {@code file} for a path. */
    public String eapSource() {
        return VirtualServerForm.file(eapCertificate) ? "file" : eapCertificate;
    }

    /** The certificate's path when it is a file; empty otherwise. */
    public String eapCertificateFile() {
        return VirtualServerForm.file(eapCertificate) ? eapCertificate : "";
    }

    public String eapCaSource() {
        return VirtualServerForm.file(eapCa) ? "file" : eapCa;
    }

    public String eapCaFile() {
        return VirtualServerForm.file(eapCa) ? eapCa : "";
    }

    /** Whether the form shows setting {@code key} of a virtual server whose stores were {@code form}'s. */
    static boolean shows(String key, AuthForm form) {
        if (List.of("auth.stores", "auth.eap.methods", "auth.eap.tls.certificate", "auth.eap.tls.key",
                "auth.eap.tls.ca", "auth.eap.tls.revocation", "auth.eap.tls.ocsp.url", "auth.eap.tls.crl",
                "auth.eap.tls.revocation.soft.fail", "auth.totp.mode", "auth.totp.digits", "auth.reject.delay")
                .contains(key)) {
            return true;
        }
        for (Store s : form.stores()) {
            for (String k : STORE_KEYS) {
                if (key.equals("auth.store." + s.name() + "." + k)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a key is one of the authentication settings this form writes (or, going to default's, removes). */
    private static boolean authKey(String key) {
        return key.startsWith("auth.") && !key.equals("auth.port");
    }

    /** {@code before} with this form's authentication settings in place of those it shows. */
    Map<String, String> settings(Map<String, String> before) {
        Map<String, String> out = new TreeMap<>(before);
        if (!own) {
            out.keySet().removeIf(AuthForm::authKey); // default's: none of its own, rules and pools included
            return out;
        }
        for (String old : list(before.get("auth.stores"))) { // the stores' keys this form shows, then the new ones
            for (String k : STORE_KEYS) {
                out.remove("auth.store." + old + "." + k);
            }
        }
        out.keySet().removeAll(List.of("auth.stores", "auth.eap.methods", "auth.eap.tls.certificate",
                "auth.eap.tls.key", "auth.eap.tls.ca", "auth.eap.tls.revocation", "auth.eap.tls.ocsp.url",
                "auth.eap.tls.crl", "auth.eap.tls.revocation.soft.fail", "auth.totp.mode", "auth.totp.digits",
                "auth.reject.delay"));
        List<Store> filled = filled();
        out.put("auth.stores", String.join(", ", filled.stream().map(Store::name).toList()));
        for (Store s : filled) {
            String p = "auth.store." + s.name() + ".";
            out.put(p + "type", s.type());
            switch (s.type()) {
                case "file" -> out.put(p + "path", s.path());
                case "sql" -> {
                    out.put(p + "url", s.url());
                    Texts.put(out, p + "user", s.user());
                }
                case "ldap" -> {
                    out.put(p + "url", s.url());
                    out.put(p + "base.dn", s.baseDn());
                    Texts.put(out, p + "bind.dn", s.bindDn());
                    Texts.put(out, p + "user.filter", s.userFilter());
                }
                default -> { }
            }
            if (s.chap()) {
                out.put(p + "chap", "true");
            }
            if (s.mschap()) {
                out.put(p + "mschap", "true");
            }
        }
        List<String> kept = list(before.get("auth.eap.methods")).stream().filter(m -> !EAP.contains(m)).toList();
        List<String> methods = new ArrayList<>(EAP.stream().filter(eapMethods::contains).toList());
        methods.addAll(kept); // pwd, SIM, AKA: set in the configuration, kept as they are
        out.put("auth.eap.methods", String.join(", ", methods));
        Texts.put(out, "auth.eap.tls.certificate", eapCertificate);
        Texts.put(out, "auth.eap.tls.key", eapKey);
        Texts.put(out, "auth.eap.tls.ca", eapCa);
        Texts.put(out, "auth.eap.tls.revocation", eapRevocation.mode());
        Texts.put(out, "auth.eap.tls.ocsp.url", eapRevocation.ocspUrl());
        Texts.put(out, "auth.eap.tls.crl", eapRevocation.crl());
        Texts.put(out, "auth.eap.tls.revocation.soft.fail", eapRevocation.softFail() ? "true" : "");
        out.put("auth.totp.mode", totpMode.equals("append") ? "append" : "challenge");
        out.put("auth.totp.digits", totpDigits.equals("8") ? "8" : "6");
        out.put("auth.reject.delay", REJECT_DELAYS.contains(rejectDelay) ? rejectDelay : "1s");
        return out;
    }

    /**
     * The secrets to send: a store's new password set; a password no store uses any more (a store removed, or no
     * longer SQL or LDAP, or default's settings again) removed ({@code null}). Others are kept by the servers.
     */
    Map<String, String> secrets(Set<String> had) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new TreeSet<>();
        if (own) {
            for (Store s : filled()) {
                String key = s.secretKey();
                if (key == null) {
                    continue;
                }
                used.add(key);
                if (!s.password().isEmpty()) {
                    out.put(key, s.password());
                }
            }
        }
        for (String key : had) {
            boolean storeSecret = key.startsWith("auth.store.");
            if ((!own && key.startsWith("auth.")) || (own && storeSecret && !used.contains(key))) {
                out.put(key, null);
            }
        }
        return out;
    }
}
