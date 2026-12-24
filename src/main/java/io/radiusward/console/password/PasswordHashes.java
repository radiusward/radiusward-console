/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.password;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.wildfly.security.password.Password;
import org.wildfly.security.password.PasswordFactory;
import org.wildfly.security.password.WildFlyElytronPasswordProvider;
import org.wildfly.security.password.interfaces.BCryptPassword;
import org.wildfly.security.password.spec.EncryptablePasswordSpec;
import org.wildfly.security.password.spec.IteratedSaltedPasswordAlgorithmSpec;
import org.wildfly.security.password.util.ModularCrypt;

/**
 * Operators' password hashes: bcrypt with a random 16-byte salt, in modular crypt format ({@code $2a$12$...}), the
 * format the console's JDBC realm checks. bcrypt reads only the first 72 bytes of a password, so longer ones are
 * refused rather than cut short.
 */
public final class PasswordHashes {

    /** bcrypt's limit: bytes beyond it would be ignored. */
    public static final int MAX_BYTES = 72;

    private static final Pattern BCRYPT = Pattern.compile("^\\$2[aby]\\$(\\d{2})\\$.{53}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final java.util.function.IntSupplier cost;
    private final java.util.function.IntSupplier minLength;

    public PasswordHashes(int cost, int minLength) {
        if (cost < 10 || cost > 16) {
            throw new IllegalArgumentException("console.password.bcrypt-cost must be 10 to 16, not " + cost);
        }
        if (minLength < 8 || minLength > MAX_BYTES) {
            throw new IllegalArgumentException("console.password.min-length must be 8 to 72, not " + minLength);
        }
        this.cost = () -> cost;
        this.minLength = () -> minLength;
    }

    /** Cost and shortest length read at each use, so a change in Settings applies to the next password; Settings checks the bounds. */
    public PasswordHashes(java.util.function.IntSupplier cost, java.util.function.IntSupplier minLength) {
        this.cost = cost;
        this.minLength = minLength;
    }

    public int cost() {
        return cost.getAsInt();
    }

    /** Whether bcrypt would ignore part of {@code password}. */
    public static boolean tooLong(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES;
    }

    /** Why {@code password} may not be set as a new password, or {@code null} if it may. */
    public String problemWith(String password) {
        int min = minLength.getAsInt();
        if (password.codePointCount(0, password.length()) < min) {
            return "a password needs at least " + min + " characters";
        }
        if (tooLong(password)) {
            return "a password may have at most " + MAX_BYTES + " bytes (fewer characters outside ASCII)";
        }
        return null;
    }

    /** The hash of a new password, after the length rules. */
    public String hashNew(String password) {
        String problem = problemWith(password);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        return hash(password);
    }

    /** A new hash of a password that was just verified at login; its length is not judged again. */
    public String rehash(String password) {
        if (tooLong(password)) {
            throw new IllegalArgumentException("longer than " + MAX_BYTES + " bytes");
        }
        return hash(password);
    }

    /** Whether {@code stored} is not bcrypt, or bcrypt at a lower cost than new hashes get. */
    public boolean needsRehash(String stored) {
        Matcher m = BCRYPT.matcher(stored);
        return !m.matches() || Integer.parseInt(m.group(1)) < cost.getAsInt();
    }

    /** Whether {@code password} matches the bcrypt hash {@code stored}. */
    public static boolean matches(String password, String stored) {
        try {
            PasswordFactory factory = factory();
            Password decoded = factory.translate(ModularCrypt.decode(stored));
            return factory.verify(decoded, password.toCharArray());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    private String hash(String password) {
        byte[] salt = new byte[BCryptPassword.BCRYPT_SALT_SIZE];
        RANDOM.nextBytes(salt);
        try {
            Password p = factory()
                    .generatePassword(new EncryptablePasswordSpec(
                            password.toCharArray(), new IteratedSaltedPasswordAlgorithmSpec(cost.getAsInt(), salt)));
            return ModularCrypt.encodeAsString(p);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("bcrypt is part of Elytron: " + e.getMessage(), e);
        }
    }

    private static PasswordFactory factory() throws GeneralSecurityException {
        return PasswordFactory.getInstance(
                BCryptPassword.ALGORITHM_BCRYPT, WildFlyElytronPasswordProvider.getInstance());
    }
}
