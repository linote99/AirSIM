package com.airsim.remote;

import org.bouncycastle.math.ec.rfc7748.X25519;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Protocol-compatible copy of AirSIM's X25519/HKDF/AES-GCM pairing primitive.
 * The server side lives in android/phone-control-app; keep both implementations
 * in sync when the pairing protocol changes.
 */
public final class PairingCrypto {
    private static final byte[] INFO_PREFIX = "AirSIMPair/v1:".getBytes(StandardCharsets.UTF_8);

    private PairingCrypto() {}

    public static final class KeyMaterial {
        public final byte[] privateRaw;
        public final byte[] publicRaw;

        private KeyMaterial(byte[] privateRaw, byte[] publicRaw) {
            this.privateRaw = privateRaw;
            this.publicRaw = publicRaw;
        }
    }

    public static KeyMaterial generateKeyMaterial() throws GeneralSecurityException {
        byte[] privateKey = new byte[32];
        byte[] publicKey = new byte[32];
        X25519.generatePrivateKey(new SecureRandom(), privateKey);
        X25519.generatePublicKey(privateKey, 0, publicKey, 0);
        return new KeyMaterial(privateKey, publicKey);
    }

    public static byte[] sharedSecret(byte[] privateRaw, byte[] publicRaw)
            throws GeneralSecurityException {
        if (privateRaw.length != 32 || publicRaw.length != 32) {
            throw new GeneralSecurityException("X25519 key must be 32 bytes");
        }
        byte[] shared = new byte[32];
        if (!X25519.calculateAgreement(privateRaw, 0, publicRaw, 0, shared, 0)) {
            throw new GeneralSecurityException("invalid X25519 peer key");
        }
        return shared;
    }

    public static byte[] deriveKey(byte[] sharedSecret, String sessionID, String code)
            throws GeneralSecurityException {
        if (sharedSecret.length != 32 || sessionID == null || code == null
                || !code.matches("[0-9]{6}")) {
            throw new GeneralSecurityException("invalid pairing key inputs");
        }
        byte[] salt = sessionID.getBytes(StandardCharsets.UTF_8);
        byte[] info = concat(INFO_PREFIX, code.getBytes(StandardCharsets.UTF_8));
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] pseudoRandomKey = hmac.doFinal(sharedSecret);
        hmac.init(new SecretKeySpec(pseudoRandomKey, "HmacSHA256"));
        hmac.update(info);
        hmac.update((byte) 1);
        return Arrays.copyOf(hmac.doFinal(), 32);
    }

    public static byte[] open(byte[] combined, byte[] key, String aad)
            throws GeneralSecurityException {
        if (combined.length < 12 + 16 || key.length != 32) {
            throw new GeneralSecurityException("invalid AES-GCM payload");
        }
        byte[] nonce = Arrays.copyOfRange(combined, 0, 12);
        byte[] ciphertextAndTag = Arrays.copyOfRange(combined, 12, combined.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(ciphertextAndTag);
    }

    public static byte[] seal(byte[] plaintext, byte[] key, String aad)
            throws GeneralSecurityException {
        if (key.length != 32) throw new GeneralSecurityException("invalid AES-GCM key");
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return concat(nonce, cipher.doFinal(plaintext));
    }

    public static String base64URL(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    public static byte[] decodeBase64URL(String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    public static byte[] randomSecret() {
        byte[] value = new byte[32];
        new SecureRandom().nextBytes(value);
        return value;
    }

    private static byte[] concat(byte[] first, byte[] second) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(first.length + second.length);
        output.write(first, 0, first.length);
        output.write(second, 0, second.length);
        return output.toByteArray();
    }
}
