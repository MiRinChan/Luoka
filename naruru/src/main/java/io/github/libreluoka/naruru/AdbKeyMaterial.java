package io.github.libreluoka.naruru;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import javax.crypto.Cipher;

/** Per-install RSA identity shared by Wireless debugging pairing and transport TLS. */
final class AdbKeyMaterial {
    private static final String PRIVATE_KEY_FILE = "wireless-adb-key.pk8";
    private static final String CERTIFICATE_FILE = "wireless-adb-cert.der";
    private static final int RSA_BITS = 2048;
    private static final int RSA_BYTES = RSA_BITS / 8;
    private static final int ADB_PUBLIC_KEY_BYTES = 4 + 4 + RSA_BYTES + RSA_BYTES + 4;
    private static final byte[] SHA256_WITH_RSA = derSequence(
            derOid(1, 2, 840, 113549, 1, 1, 11), derNull());
    // Standard ASN.1 DigestInfo prefix for SHA-1 used by ADB RSA AUTH_SIGNATURE.
    private static final byte[] ADB_SHA1_DIGEST_INFO_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    };
    private static final SecureRandom RANDOM = new SecureRandom();

    final PrivateKey privateKey;
    final X509Certificate certificate;
    final String adbPublicKey;

    private AdbKeyMaterial(PrivateKey privateKey, X509Certificate certificate)
            throws GeneralSecurityException {
        this.privateKey = privateKey;
        this.certificate = certificate;
        this.adbPublicKey = encodeAdbPublicKey((RSAPublicKey) certificate.getPublicKey());
        verifyPair(privateKey, certificate);
    }

    static AdbKeyMaterial loadOrCreate(File directory) throws IOException, GeneralSecurityException {
        if (directory == null) throw new IOException("Wireless ADB key directory is unavailable");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create Wireless ADB key directory");
        }
        File keyFile = new File(directory, PRIVATE_KEY_FILE);
        File certFile = new File(directory, CERTIFICATE_FILE);
        try {
            if (keyFile.isFile() && certFile.isFile()) return load(keyFile, certFile);
        } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
            // A partial or corrupt identity is replaced as a unit below.
        }

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(RSA_BITS, RANDOM);
        KeyPair pair = generator.generateKeyPair();
        X509Certificate certificate = createCertificate(pair);
        AdbKeyMaterial material = new AdbKeyMaterial(pair.getPrivate(), certificate);
        writePrivateFile(keyFile, pair.getPrivate().getEncoded());
        try {
            writePrivateFile(certFile, certificate.getEncoded());
        } catch (IOException | GeneralSecurityException e) {
            try {
                CompatIo.deleteIfExists(keyFile);
            } catch (IOException ignored) {
            }
            throw e;
        }
        return material;
    }

    String privateKeyPem() {
        return pem("PRIVATE KEY", privateKey.getEncoded());
    }

    String certificatePem() throws GeneralSecurityException {
        return pem("CERTIFICATE", certificate.getEncoded());
    }

    /** Signs a raw 20-byte ADB AUTH token using standard RSA/ECB/PKCS1Padding DigestInfo. */
    byte[] signAdbAuthToken(byte[] token) throws GeneralSecurityException {
        if (token == null || token.length != 20) {
            throw new GeneralSecurityException("Invalid ADB AUTH token length");
        }
        byte[] digestInfo = new byte[ADB_SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(ADB_SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0,
                ADB_SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, ADB_SHA1_DIGEST_INFO_PREFIX.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(digestInfo);
    }

    private static AdbKeyMaterial load(File keyFile, File certFile)
            throws IOException, GeneralSecurityException {
        byte[] keyBytes = CompatIo.readAllBytes(keyFile);
        byte[] certBytes = CompatIo.readAllBytes(certFile);
        KeyFactory factory = KeyFactory.getInstance("RSA");
        PrivateKey key = factory.generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        X509Certificate certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certBytes));
        return new AdbKeyMaterial(key, certificate);
    }

    private static void writePrivateFile(File target, byte[] bytes) throws IOException {
        CompatIo.writeAtomically(target, bytes, true);
    }

    private static X509Certificate createCertificate(KeyPair pair)
            throws GeneralSecurityException {
        long now = System.currentTimeMillis();
        Date notBefore = new Date(now - 24L * 60 * 60 * 1000);
        Date notAfter = new Date(now + 10L * 365 * 24 * 60 * 60 * 1000);
        byte[] name = derSequence(derSet(derSequence(
                derOid(2, 5, 4, 3), derUtf8("LibreLuoka"))));
        byte[] serial = new byte[16];
        RANDOM.nextBytes(serial);
        serial[0] &= 0x7f;
        if (allZero(serial)) serial[serial.length - 1] = 1;
        byte[] tbs = derSequence(
                derExplicit(0, derInteger(BigInteger.valueOf(2))),
                derInteger(new BigInteger(1, serial)),
                SHA256_WITH_RSA,
                name,
                derSequence(derUtcTime(notBefore), derUtcTime(notAfter)),
                name,
                pair.getPublic().getEncoded());
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate(), RANDOM);
        signer.update(tbs);
        byte[] encoded = derSequence(tbs, SHA256_WITH_RSA, derBitString(signer.sign()));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
    }

    private static void verifyPair(PrivateKey key, X509Certificate certificate)
            throws GeneralSecurityException {
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(key, RANDOM);
        signer.update(challenge);
        byte[] signature = signer.sign();
        signer.initVerify(certificate.getPublicKey());
        signer.update(challenge);
        if (!signer.verify(signature)) throw new GeneralSecurityException("Wireless ADB key mismatch");
        certificate.checkValidity();
    }

    private static String encodeAdbPublicKey(RSAPublicKey key) throws GeneralSecurityException {
        BigInteger modulus = key.getModulus();
        if (modulus.bitLength() > RSA_BITS || key.getPublicExponent().bitLength() > 32) {
            throw new GeneralSecurityException("Unsupported Wireless ADB RSA key");
        }
        BigInteger wordModulus = BigInteger.ONE.shiftLeft(32);
        long n0inv = modulus.mod(wordModulus).modInverse(wordModulus).negate()
                .mod(wordModulus).longValue();
        BigInteger rSquared = BigInteger.ONE.shiftLeft(RSA_BITS * 2).mod(modulus);
        ByteBuffer output = ByteBuffer.allocate(ADB_PUBLIC_KEY_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(RSA_BITS / 32);
        output.putInt((int) n0inv);
        output.put(fixedLittleEndian(modulus, RSA_BYTES));
        output.put(fixedLittleEndian(rSquared, RSA_BYTES));
        output.putInt(key.getPublicExponent().intValue());
        return CompatIo.encodeBase64(output.array(), 0) + " libreluoka@android";
    }

    private static byte[] fixedLittleEndian(BigInteger value, int size)
            throws GeneralSecurityException {
        byte[] source = value.toByteArray();
        int start = source.length > 1 && source[0] == 0 ? 1 : 0;
        int length = source.length - start;
        if (length > size) throw new GeneralSecurityException("RSA value is too large");
        byte[] output = new byte[size];
        for (int i = 0; i < length; i++) output[i] = source[source.length - 1 - i];
        return output;
    }

    private static String pem(String type, byte[] bytes) {
        return "-----BEGIN " + type + "-----\n"
                + CompatIo.encodeBase64(bytes, 64)
                + "\n-----END " + type + "-----\n";
    }

    private static boolean allZero(byte[] bytes) {
        for (byte value : bytes) if (value != 0) return false;
        return true;
    }

    private static byte[] derSequence(byte[]... values) {
        return derValue(0x30, concatenate(values));
    }

    private static byte[] derSet(byte[] value) {
        return derValue(0x31, value);
    }

    private static byte[] derExplicit(int tag, byte[] value) {
        return derValue(0xa0 + tag, value);
    }

    private static byte[] derInteger(BigInteger value) {
        return derValue(0x02, value.toByteArray());
    }

    private static byte[] derNull() {
        return derValue(0x05, new byte[0]);
    }

    private static byte[] derUtf8(String value) {
        return derValue(0x0c, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(Date value) {
        SimpleDateFormat format = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return derValue(0x17, format.format(value).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derBitString(byte[] value) {
        byte[] content = new byte[value.length + 1];
        System.arraycopy(value, 0, content, 1, value.length);
        return derValue(0x03, content);
    }

    private static byte[] derOid(long... components) {
        if (components.length < 2 || components[0] > 2 || components[1] > 39) {
            throw new IllegalArgumentException("Invalid OID");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write((int) (components[0] * 40 + components[1]));
        for (int i = 2; i < components.length; i++) {
            long value = components[i];
            byte[] encoded = new byte[10];
            int position = encoded.length;
            encoded[--position] = (byte) (value & 0x7f);
            while ((value >>>= 7) != 0) encoded[--position] = (byte) (0x80 | (value & 0x7f));
            output.write(encoded, position, encoded.length - position);
        }
        return derValue(0x06, output.toByteArray());
    }

    private static byte[] derValue(int tag, byte[] content) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(tag);
        int length = content.length;
        if (length < 128) {
            output.write(length);
        } else {
            int count = 0;
            for (int value = length; value != 0; value >>>= 8) count++;
            output.write(0x80 | count);
            for (int shift = (count - 1) * 8; shift >= 0; shift -= 8) {
                output.write((length >>> shift) & 0xff);
            }
        }
        output.write(content, 0, content.length);
        return output.toByteArray();
    }

    private static byte[] concatenate(byte[]... values) {
        int length = Arrays.stream(values).mapToInt(value -> value.length).sum();
        byte[] output = new byte[length];
        int position = 0;
        for (byte[] value : values) {
            System.arraycopy(value, 0, output, position, value.length);
            position += value.length;
        }
        return output;
    }
}
