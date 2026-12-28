package io.github.libreluoka.naruru;

import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import javax.security.auth.x500.X500Principal;

public class AdbTlsKeyManagerTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void sendsPairedRsaIdentityDespiteDifferentRequestedIssuer() throws Exception {
        AdbKeyMaterial identity = AdbKeyMaterial.loadOrCreate(folder.newFolder());
        AdbTlsKeyManager manager = new AdbTlsKeyManager(identity);
        X500Principal[] issuers = {new X500Principal("CN=adb-known-key")};
        String alias = manager.chooseClientAlias(new String[] {"EC", "RSA"}, issuers, null);
        assertNotNull(alias);
        assertSame(identity.privateKey, manager.getPrivateKey(alias));
        assertSame(identity.certificate, manager.getCertificateChain(alias)[0]);
        assertEquals(alias, manager.chooseEngineClientAlias(new String[] {"RSA"}, issuers, null));
        assertNull(manager.chooseClientAlias(new String[] {"EC"}, issuers, null));
        assertNull(manager.getPrivateKey("other"));
        assertNull(manager.getCertificateChain("other"));
        assertNull(manager.chooseServerAlias("RSA", issuers, null));
    }
}
