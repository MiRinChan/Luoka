package io.github.libreluoka.naruru;

import java.net.Socket;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

/** ADB authenticates the paired RSA public key rather than a PKI issuer chain. */
final class AdbTlsKeyManager extends X509ExtendedKeyManager {
    private static final String ALIAS = "libreluoka-adb";
    private final AdbKeyMaterial identity;
    AdbTlsKeyManager(AdbKeyMaterial identity) { this.identity = identity; }

    private static boolean supports(String[] types) {
        if (types == null) return false;
        for (String type : types) if ("RSA".equals(type)) return true;
        return false;
    }
    @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
        return supports(types) ? ALIAS : null;
    }
    @Override public String chooseEngineClientAlias(String[] types, Principal[] issuers,
                                                   SSLEngine engine) {
        return supports(types) ? ALIAS : null;
    }
    @Override public String[] getClientAliases(String type, Principal[] issuers) {
        return "RSA".equals(type) ? new String[] {ALIAS} : null;
    }
    @Override public X509Certificate[] getCertificateChain(String alias) {
        return ALIAS.equals(alias) ? new X509Certificate[] {identity.certificate} : null;
    }
    @Override public PrivateKey getPrivateKey(String alias) {
        return ALIAS.equals(alias) ? identity.privateKey : null;
    }
    @Override public String[] getServerAliases(String type, Principal[] issuers) { return null; }
    @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
        return null;
    }
}
