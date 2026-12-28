package io.github.libreluoka.naruru;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import org.junit.Test;

public class AdbKeyMaterialTest {
    @Test
    public void createsValidPersistentIdentityAndAdbPublicKey() throws Exception {
        File directory = Files.createTempDirectory("libreluoka-adb-key").toFile();
        AdbKeyMaterial first = AdbKeyMaterial.loadOrCreate(directory);
        AdbKeyMaterial second = AdbKeyMaterial.loadOrCreate(directory);

        assertArrayEquals(first.privateKey.getEncoded(), second.privateKey.getEncoded());
        assertArrayEquals(first.certificate.getEncoded(), second.certificate.getEncoded());
        assertEquals(first.adbPublicKey, second.adbPublicKey);
        assertTrue(first.privateKeyPem().startsWith("-----BEGIN PRIVATE KEY-----\n"));
        assertTrue(first.certificatePem().startsWith("-----BEGIN CERTIFICATE-----\n"));

        String encoded = first.adbPublicKey.substring(0, first.adbPublicKey.indexOf(' '));
        byte[] binary = Base64.getDecoder().decode(encoded);
        assertEquals(524, binary.length);
        ByteBuffer words = ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(64, words.getInt());
        long n0inv = Integer.toUnsignedLong(words.getInt());
        byte[] modulusLe = new byte[256];
        words.get(modulusLe);
        byte[] rrLe = new byte[256];
        words.get(rrLe);
        long exponent = Integer.toUnsignedLong(words.getInt());

        RSAPublicKey publicKey = (RSAPublicKey) first.certificate.getPublicKey();
        BigInteger modulus = fromLittleEndian(modulusLe);
        assertEquals(publicKey.getModulus(), modulus);
        assertEquals(publicKey.getPublicExponent().longValue(), exponent);
        BigInteger wordModulus = BigInteger.ONE.shiftLeft(32);
        assertEquals(BigInteger.ZERO, modulus.multiply(BigInteger.valueOf(n0inv))
                .add(BigInteger.ONE).mod(wordModulus));
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(modulus), fromLittleEndian(rrLe));

        byte[] message = "wireless-adb-test".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(first.privateKey);
        signature.update(message);
        byte[] signed = signature.sign();
        signature.initVerify(first.certificate.getPublicKey());
        signature.update(message);
        assertTrue(signature.verify(signed));
    }

    @Test
    public void replacesCorruptIdentityAsAUnit() throws Exception {
        File directory = Files.createTempDirectory("libreluoka-adb-key-corrupt").toFile();
        AdbKeyMaterial first = AdbKeyMaterial.loadOrCreate(directory);
        Files.write(new File(directory, "wireless-adb-key.pk8").toPath(), new byte[] {1, 2, 3});
        AdbKeyMaterial replacement = AdbKeyMaterial.loadOrCreate(directory);

        assertNotEquals(Base64.getEncoder().encodeToString(first.privateKey.getEncoded()),
                Base64.getEncoder().encodeToString(replacement.privateKey.getEncoded()));
        assertTrue(replacement.certificate.getNotAfter().after(new java.util.Date()));
    }

    @Test
    public void repeatedLoadPreservesExistingKeyAndCertificateBytes() throws Exception {
        File directory = Files.createTempDirectory("libreluoka-adb-key-stable").toFile();
        AdbKeyMaterial.loadOrCreate(directory);
        File keyFile = new File(directory, "wireless-adb-key.pk8");
        File certFile = new File(directory, "wireless-adb-cert.der");
        byte[] keyBytesBefore = Files.readAllBytes(keyFile.toPath());
        byte[] certBytesBefore = Files.readAllBytes(certFile.toPath());

        AdbKeyMaterial reloaded = AdbKeyMaterial.loadOrCreate(directory);
        assertArrayEquals(keyBytesBefore, Files.readAllBytes(keyFile.toPath()));
        assertArrayEquals(certBytesBefore, Files.readAllBytes(certFile.toPath()));
        assertArrayEquals(keyBytesBefore, reloaded.privateKey.getEncoded());
        assertArrayEquals(certBytesBefore, reloaded.certificate.getEncoded());
    }

    private static BigInteger fromLittleEndian(byte[] input) {
        byte[] bigEndian = new byte[input.length];
        for (int i = 0; i < input.length; i++) bigEndian[input.length - 1 - i] = input[i];
        return new BigInteger(1, bigEndian);
    }
}
