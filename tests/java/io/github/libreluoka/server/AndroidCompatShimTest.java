package io.github.libreluoka.server;

import android.os.Bundle;
import android.os.IBinder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Reflective host-JVM tests for API 24–37 shims in {@link AndroidCompat} and
 * {@link UserServiceLaunchCommand} (avoids calling Android stub constructors).
 */
public final class AndroidCompatShimTest {
    public static final class FakeSignature {
        private final byte[] bytes;

        FakeSignature(byte[] bytes) {
            this.bytes = bytes;
        }

        public byte[] toByteArray() {
            return bytes;
        }
    }

    public static final class FakeSigningInfo {
        private final FakeSignature[] signers;

        FakeSigningInfo(FakeSignature[] signers) {
            this.signers = signers;
        }

        public FakeSignature[] getApkContentsSigners() {
            return signers;
        }
    }

    public static final class FakePackageInfoApi24 {
        public FakeSignature[] signatures;

        FakePackageInfoApi24(byte[] cert) {
            this.signatures = new FakeSignature[]{new FakeSignature(cert)};
        }
    }

    public static final class FakePackageInfoApi28 {
        public FakeSigningInfo signingInfo;
        public FakeSignature[] signatures;

        FakePackageInfoApi28(byte[] modernCert, byte[] legacyCert) {
            this.signingInfo = modernCert == null
                    ? null : new FakeSigningInfo(new FakeSignature[]{new FakeSignature(modernCert)});
            this.signatures = legacyCert == null
                    ? null : new FakeSignature[]{new FakeSignature(legacyCert)};
        }
    }

    public static final class FakeHolder {
        public Object provider;

        FakeHolder(Object provider) {
            this.provider = provider;
        }
    }

    public static final class ProviderApi24 {
        String lastCall;

        public Bundle call(String authority, String method, String arg, Bundle extras) {
            lastCall = "api24:" + authority + ":" + method + ":" + arg;
            return extras;
        }
    }

    public static final class ProviderApi29 {
        String lastCall;

        public Bundle call(String callingPkg, String authority, String method,
                String arg, Bundle extras) {
            lastCall = "api29:" + callingPkg + ":" + authority + ":" + method;
            return extras;
        }
    }

    public static final class ProviderApi30 {
        String lastCall;

        public Bundle call(String callingPkg, String featureId, String authority,
                String method, String arg, Bundle extras) {
            lastCall = "api30:" + callingPkg + ":" + featureId + ":" + authority + ":" + method;
            return extras;
        }
    }

    public static final class ActivityManagerApi24 {
        final Object provider = new Object();
        String lastAction;

        public FakeHolder getContentProviderExternal(String name, int userId, IBinder token) {
            lastAction = "get24:" + name + ":" + userId;
            return new FakeHolder(provider);
        }

        public void removeContentProviderExternal(String name, IBinder token) {
            lastAction = "remove24:" + name;
        }
    }

    public static final class ActivityManagerApi29 {
        final Object provider = new Object();
        String lastAction;

        public FakeHolder getContentProviderExternal(
                String name, int userId, IBinder token, String tag) {
            lastAction = "get29:" + name + ":" + userId + ":" + tag;
            return new FakeHolder(provider);
        }

        public void removeContentProviderExternalAsUser(String name, IBinder token, int userId) {
            lastAction = "removeAsUser:" + name + ":" + userId;
        }

        public void removeContentProviderExternal(String name, IBinder token) {
            lastAction = "remove:" + name;
        }
    }

    public static void main(String[] args) throws Exception {
        testBase64UrlNoPadding();
        testSignatureFlags();
        testSigningDigestShims();
        testContentProviderCallSignatures();
        testExternalProviderShims();
        testUserServiceLaunchCommandApiLevels();
        System.out.println("all AndroidCompat shim tests passed");
    }

    private static void testBase64UrlNoPadding() {
        byte[][] samples = {
                new byte[0],
                new byte[]{0},
                new byte[]{1, 2},
                new byte[]{(byte) 0xfb, (byte) 0xff, (byte) 0xfe},
                "libreluoka-api24-token".getBytes(StandardCharsets.UTF_8),
                new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
        };
        for (byte[] sample : samples) {
            String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(sample);
            String actual = AndroidCompat.base64UrlNoPadding(sample);
            assertEquals(expected, actual);
        }
    }

    private static void testSignatureFlags() {
        for (int sdk = 24; sdk <= 27; sdk++) {
            assertEquals(AndroidCompat.GET_SIGNATURES, AndroidCompat.packageInfoSignatureFlags(sdk));
        }
        for (int sdk = 28; sdk <= 37; sdk++) {
            assertEquals(AndroidCompat.GET_SIGNING_CERTIFICATES,
                    AndroidCompat.packageInfoSignatureFlags(sdk));
        }
    }

    private static void testSigningDigestShims() throws Exception {
        byte[] legacyCert = "legacy-cert-api24".getBytes(StandardCharsets.UTF_8);
        byte[] modernCert = "modern-cert-api28".getBytes(StandardCharsets.UTF_8);
        String legacyDigest = sha256(legacyCert);
        String modernDigest = sha256(modernCert);

        assertEquals(legacyDigest,
                AndroidCompat.signingDigestFromPackageInfo(new FakePackageInfoApi24(legacyCert), 24));
        assertEquals(modernDigest,
                AndroidCompat.signingDigestFromPackageInfo(
                        new FakePackageInfoApi28(modernCert, legacyCert), 28));
        assertEquals(legacyDigest,
                AndroidCompat.signingDigestFromPackageInfo(
                        new FakePackageInfoApi28(null, legacyCert), 28));
        assertEquals(legacyDigest,
                AndroidCompat.signingDigestFromPackageInfo(
                        new FakePackageInfoApi28(modernCert, legacyCert), 24));
        assertEquals("", AndroidCompat.signingDigestFromPackageInfo(null, 24));
    }

    private static void testContentProviderCallSignatures() throws Exception {
        ProviderApi24 p24 = new ProviderApi24();
        AndroidCompat.callContentProvider(p24, 24, "auth.p24", 2000, "com.android.shell",
                "sendBinder", "arg1", null);
        assertEquals("api24:auth.p24:sendBinder:arg1", p24.lastCall);

        ProviderApi29 p29 = new ProviderApi29();
        AndroidCompat.callContentProvider(p29, 29, "auth.p29", 2000, "com.android.shell",
                "sendBinder", null, null);
        assertEquals("api29:com.android.shell:auth.p29:sendBinder", p29.lastCall);

        ProviderApi30 p30 = new ProviderApi30();
        AndroidCompat.callContentProvider(p30, 30, "auth.p30", 2000, "com.android.shell",
                "getBinder", null, null);
        assertEquals("api30:com.android.shell:null:auth.p30:getBinder", p30.lastCall);
    }

    private static void testExternalProviderShims() throws Exception {
        ActivityManagerApi24 am24 = new ActivityManagerApi24();
        Object p24 = AndroidCompat.getContentProviderExternal(am24, "auth.a", 0, null, "tag");
        if (p24 != am24.provider) throw new AssertionError("expected API 24 provider");
        assertEquals("get24:auth.a:0", am24.lastAction);
        AndroidCompat.removeContentProviderExternal(am24, "auth.a", 0, null);
        assertEquals("remove24:auth.a", am24.lastAction);

        ActivityManagerApi29 am29 = new ActivityManagerApi29();
        Object p29 = AndroidCompat.getContentProviderExternal(am29, "auth.b", 10, null, "shell");
        if (p29 != am29.provider) throw new AssertionError("expected API 29 provider");
        assertEquals("get29:auth.b:10:shell", am29.lastAction);
        AndroidCompat.removeContentProviderExternal(am29, "auth.b", 10, null);
        assertEquals("removeAsUser:auth.b:10", am29.lastAction);
        AndroidCompat.removeContentProviderExternal(am29, "auth.b", 0, null);
        assertEquals("remove:auth.b", am29.lastAction);
    }

    private static void testUserServiceLaunchCommandApiLevels() {
        List<String> cmd24 = Arrays.asList(UserServiceLaunchCommand.build(
                "/system/bin/app_process", "pkg:svc", "tok", "pkg", "pkg.Svc",
                10001, 0, "pkg.shizuku", true, 24));
        if (!cmd24.contains("-Xrunjdwp:transport=dt_android_adb,suspend=n,server=y")
                || cmd24.contains("-XjdwpProvider:adbconnection")) {
            throw new AssertionError("unexpected API 24 debug flags: " + cmd24);
        }

        List<String> cmd28 = Arrays.asList(UserServiceLaunchCommand.build(
                "/system/bin/app_process", "pkg:svc", "tok", "pkg", "pkg.Svc",
                10001, 0, "pkg.shizuku", true, 28));
        if (!cmd28.contains("-XjdwpProvider:adbconnection")
                || cmd28.contains("-Xrunjdwp:transport=dt_android_adb,suspend=n,server=y")) {
            throw new AssertionError("unexpected API 28 debug flags: " + cmd28);
        }
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder("sha256:");
        for (byte b : hash) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static void assertEquals(Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but got <" + actual + ">");
        }
    }
}
