/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.jboss.logging.Logger;

/**
 * Secrets the console must read back (one-time code secrets; later controller and gateway keys), encrypted with
 * AES-256-GCM from the JDK. The key is 32 random bytes, base64 in a file; its id (from its hash) is stored with each
 * value, so the key can be replaced later. A wrong key or a changed value is refused, never silently read.
 */
public final class SecretBox {

    private static final Logger LOG = Logger.getLogger(SecretBox.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int IV_BYTES = 12;

    private final SecretKeySpec key;
    private final String keyId;

    public SecretBox(byte[] key) {
        if (key.length != 32) {
            throw new IllegalArgumentException("the secrets key must be 32 bytes, not " + key.length);
        }
        this.key = new SecretKeySpec(key, "AES");
        this.keyId = idOf(key);
    }

    /**
     * Reads the key from {@code file}; if there is none, makes one there (readable only by this user) and says so —
     * with several console replicas, give them all the same file instead.
     */
    public static SecretBox fromFile(Path file) {
        try {
            if (!Files.exists(file)) {
                byte[] key = new byte[32];
                RANDOM.nextBytes(key);
                Files.createDirectories(file.toAbsolutePath().getParent());
                if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                    Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                } else {
                    Files.createFile(file);
                }
                Files.writeString(file, Base64.getEncoder().encodeToString(key) + "\n", StandardCharsets.US_ASCII);
                LOG.warnf("made a new secrets key in %s; back it up with the database. With several console replicas, give"
                        + " every replica the same file (console.secrets.key-file)", file);
            }
            return new SecretBox(Base64.getDecoder().decode(Files.readString(file, StandardCharsets.US_ASCII).strip()));
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("console.secrets.key-file " + file + ": " + e.getMessage(), e);
        }
    }

    public String keyId() {
        return keyId;
    }

    public byte[] seal(byte[] plain) {
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] sealed = c.doFinal(plain);
            return ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM is part of every JDK", e);
        }
    }

    /** The plain value; refuses one sealed with another key or changed since. */
    public byte[] open(byte[] sealed, String sealedWithKey) {
        if (!keyId.equals(sealedWithKey)) {
            throw new IllegalStateException("this secret was encrypted with key " + sealedWithKey + ", not this console's key "
                    + keyId + ": check console.secrets.key-file");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, sealed, 0, IV_BYTES));
            return c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("a secret could not be decrypted: it was changed, or the key is wrong", e);
        }
    }

    static String idOf(byte[] key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key), 0, 8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
