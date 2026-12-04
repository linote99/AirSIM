package com.airsim.remote;

import java.nio.charset.StandardCharsets;

/** JVM checks for the protocol-compatible crypto and request signing copies. */
public final class RemoteProtocolTests {
    public static void main(String[] args) throws Exception {
        byte[] alicePrivate = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a");
        byte[] bobPublic = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f");
        check("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742",
                hex(PairingCrypto.sharedSecret(alicePrivate, bobPublic)));
        byte[] key = PairingCrypto.deriveKey(
                hex("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"),
                "9f9dc60b-3a36-4a0a-b87a-63a3ffb27145", "266145");
        check("a01f0098a807d3923ac6930169d7bd73ebaba0f9cb8a31381d88f576cfef7a8d", hex(key));
        byte[] sealed = hex("000102030405060708090a0b75c99492c4401dcfc20a6a6f866ccf092fef1cf95cdce42915b5d24efa51fd61134af0e9f488d4bb0bd3b1bcad3265595a84229eaa120de59e4076434505756dad54e1aa5f1ede1d30");
        check("{\"device_id\":\"device-test\",\"device_secret\":\"secret-test\"}",
                new String(PairingCrypto.open(sealed, key,
                        "9f9dc60b-3a36-4a0a-b87a-63a3ffb27145"), StandardCharsets.UTF_8));
        check("AAEC_v8", PairingCrypto.base64URL(hex("000102feff")));

        byte[] secret = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
        String canonical = VoWLANAuth.canonicalRequest(
                "GET", "/v1/health", new byte[0], 1789090000L, "nonce-1");
        check("GET\n/v1/health\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\n1789090000\nnonce-1",
                canonical);
        check("xyJYZyGVDVSARzo3dd9vM_luQBhKeneDd6vk2VWmIkE",
                VoWLANAuth.sign(secret, canonical));
        if (!VoWLANAuth.verify(secret, "xyJYZyGVDVSARzo3dd9vM_luQBhKeneDd6vk2VWmIkE", canonical)) {
            throw new AssertionError("HMAC verification failed");
        }
        if (VoWLANAuth.verify(secret, "invalid", canonical)) {
            throw new AssertionError("invalid HMAC accepted");
        }
        String pcmCanonical = VoWLANAuth.canonicalRequest(
                "PCM", "/v1/pcm", new byte[0], 1789090000L, "nonce-1");
        check("PCM\n/v1/pcm\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\n1789090000\nnonce-1",
                pcmCanonical);
        System.out.println("AirSIM remote protocol tests passed");
    }

    private static void check(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected " + expected + " but got " + actual);
        }
    }

    private static byte[] hex(String value) {
        byte[] output = new byte[value.length() / 2];
        for (int index = 0; index < output.length; index++) {
            output[index] = (byte) Integer.parseInt(value.substring(index * 2, index * 2 + 2), 16);
        }
        return output;
    }

    private static String hex(byte[] value) {
        StringBuilder output = new StringBuilder(value.length * 2);
        for (byte item : value) output.append(String.format("%02x", item & 0xff));
        return output.toString();
    }
}
