package io.github.libreluoka.naruru;

import java.io.IOException;
import java.security.GeneralSecurityException;

/** JNI adapter for application-owned AOSP-compatible pairing. */
final class WirelessAdbPairing {
    static {
        System.loadLibrary("naruru");
    }

    static String pair(String host, int port, String password, AdbKeyMaterial identity)
            throws IOException, GeneralSecurityException {
        if (host == null || host.isEmpty() || host.indexOf('\0') >= 0 || port < 1 || port > 65535) {
            throw new IOException("Invalid Wireless ADB pairing endpoint");
        }
        if (password == null || !password.matches("[0-9]{6}")) {
            throw new IOException("Pairing code must contain six digits");
        }
        if (identity == null) throw new GeneralSecurityException("Wireless ADB identity is unavailable");
        String guid = nativePair(host, port, password, identity.adbPublicKey,
                identity.certificatePem(), identity.privateKeyPem());
        if (guid == null || guid.isEmpty()) throw new IOException("Pairing returned an empty device GUID");
        return guid;
    }

    private static native String nativePair(String host, int port, String password,
            String publicKey, String certificatePem, String privateKeyPem) throws IOException;
}
