package io.github.libreluoka.server;

import android.content.AttributionSource;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.BadParcelableException;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.MessageDigest;

/**
 * Android API 24–37 compatibility shims for server classes executed in standalone
 * {@code app_process} DEX without AGP core-library desugaring.
 *
 * <p>Classes introduced after API 24 (such as {@link AttributionSource} and
 * {@link SigningInfo}) and methods introduced after API 24 (such as
 * {@code Bundle.getParcelable(String, Class)} and {@code Parcel.enforceNoDataAvail()})
 * are isolated in SDK-gated nested helper classes so ART on API 24–32 never triggers
 * {@code VerifyError} during class verification.
 */
final class AndroidCompat {
    private static final String DEFAULT_CALLING_PACKAGE = "com.android.shell";
    private static final char[] BASE64_URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    // PackageManager flags (avoid compile-time API-level drift).
    static final int GET_SIGNATURES = 0x00000040;
    static final int GET_SIGNING_CERTIFICATES = 0x08000000;

    private AndroidCompat() {}

    static final class Api28 {
        private Api28() {}

        static Signature[] getSigningCertificates(PackageInfo packageInfo) {
            SigningInfo signingInfo = packageInfo.signingInfo;
            return signingInfo == null ? null : signingInfo.getApkContentsSigners();
        }

        static long getLongVersionCode(PackageInfo packageInfo) {
            return packageInfo.getLongVersionCode();
        }
    }

    static final class Api31 {
        private Api31() {}

        static Bundle call(Object provider, int callingUid, String callingPackage,
                String authority, String method, String arg, Bundle extras) throws Exception {
            AttributionSource attribution = new AttributionSource.Builder(callingUid)
                    .setPackageName(callingPackage)
                    .build();
            Method callMethod = provider.getClass().getMethod("call",
                    AttributionSource.class, String.class, String.class,
                    String.class, Bundle.class);
            return (Bundle) callMethod.invoke(provider, attribution, authority,
                    method, arg, extras);
        }
    }

    static final class Api33 {
        private Api33() {}

        static <T extends Parcelable> T getParcelable(Bundle bundle, String key, Class<T> clazz) {
            return bundle.getParcelable(key, clazz);
        }

        static void enforceNoDataAvail(Parcel parcel) {
            parcel.enforceNoDataAvail();
        }
    }

    static <T extends Parcelable> T getParcelable(Bundle bundle, String key, Class<T> clazz) {
        if (bundle == null) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            return Api33.getParcelable(bundle, key, clazz);
        }
        return getParcelableLegacy(bundle, key, clazz);
    }

    @SuppressWarnings("deprecation")
    private static <T extends Parcelable> T getParcelableLegacy(
            Bundle bundle, String key, Class<T> clazz) {
        Parcelable value = bundle.getParcelable(key);
        return clazz.isInstance(value) ? clazz.cast(value) : null;
    }

    static void enforceNoDataAvail(Parcel parcel) {
        if (Build.VERSION.SDK_INT >= 33) {
            Api33.enforceNoDataAvail(parcel);
            return;
        }
        if (parcel.dataAvail() != 0) {
            throw new BadParcelableException("Parcel data not fully consumed");
        }
    }

    static Object asActivityManager(IBinder activityBinder) throws Exception {
        if (activityBinder == null) {
            throw new IllegalStateException("activity service unavailable");
        }
        try {
            // API 26+: android.app.IActivityManager$Stub.asInterface(IBinder)
            Class<?> iamClass = Class.forName("android.app.IActivityManager$Stub");
            return iamClass.getMethod("asInterface", IBinder.class)
                    .invoke(null, activityBinder);
        } catch (ClassNotFoundException | NoSuchMethodException legacy) {
            // API 24–25: android.app.ActivityManagerNative.asInterface(IBinder)
            Class<?> amNative = Class.forName("android.app.ActivityManagerNative");
            return amNative.getMethod("asInterface", IBinder.class)
                    .invoke(null, activityBinder);
        }
    }

    static Object getContentProviderExternal(Object activityManager, String authority,
            int userId, IBinder token, String callingTag) throws Exception {
        Object holder;
        try {
            // API 29+: getContentProviderExternal(name, userId, token, tag)
            Method gcp = activityManager.getClass().getMethod("getContentProviderExternal",
                    String.class, int.class, IBinder.class, String.class);
            holder = gcp.invoke(activityManager, authority, userId, token,
                    callingTag != null ? callingTag : DEFAULT_CALLING_PACKAGE);
        } catch (NoSuchMethodException legacy) {
            // API 24–28: getContentProviderExternal(name, userId, token)
            Method gcp = activityManager.getClass().getMethod("getContentProviderExternal",
                    String.class, int.class, IBinder.class);
            holder = gcp.invoke(activityManager, authority, userId, token);
        }
        if (holder == null) return null;
        return holder.getClass().getField("provider").get(holder);
    }

    static void removeContentProviderExternal(Object activityManager, String authority,
            int userId, IBinder token) throws Exception {
        if (activityManager == null) return;
        if (userId != 0) {
            try {
                Method removeAsUser = activityManager.getClass().getMethod(
                        "removeContentProviderExternalAsUser",
                        String.class, IBinder.class, int.class);
                removeAsUser.invoke(activityManager, authority, token, userId);
                return;
            } catch (NoSuchMethodException unavailable) {
                // Fall through to removeContentProviderExternal.
            }
        }
        try {
            Method remove = activityManager.getClass().getMethod(
                    "removeContentProviderExternal", String.class, IBinder.class);
            remove.invoke(activityManager, authority, token);
        } catch (NoSuchMethodException legacy) {
            Method remove = activityManager.getClass().getMethod(
                    "removeContentProviderExternal", String.class, int.class);
            remove.invoke(activityManager, authority, Process.myUid());
        }
    }

    static Bundle callContentProvider(Object provider, String authority, int callingUid,
            String callingPackage, String method, String arg, Bundle extras) throws Exception {
        String safePackage = (callingPackage != null && !callingPackage.isEmpty())
                ? callingPackage : DEFAULT_CALLING_PACKAGE;
        return callContentProvider(provider, Build.VERSION.SDK_INT, authority,
                callingUid, safePackage, method, arg, extras);
    }

    static Bundle callContentProvider(Object provider, int sdkInt, String authority,
            int callingUid, String callingPackage, String method, String arg, Bundle extras)
            throws Exception {
        String safePackage = (callingPackage != null && !callingPackage.isEmpty())
                ? callingPackage : DEFAULT_CALLING_PACKAGE;
        if (sdkInt >= 31) {
            try {
                return Api31.call(provider, callingUid, safePackage, authority,
                        method, arg, extras);
            } catch (NoSuchMethodException unavailable) {
                // Fall through to API 30 / 29 / 24–28 signatures.
            }
        }
        try {
            // API 30: call(callingPkg, featureId, authority, method, arg, extras)
            Method call30 = provider.getClass().getMethod("call",
                    String.class, String.class, String.class,
                    String.class, String.class, Bundle.class);
            return (Bundle) call30.invoke(provider, safePackage, null, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException unavailable) {
            // Fall through.
        }
        try {
            // API 29: call(callingPkg, authority, method, arg, extras)
            Method call29 = provider.getClass().getMethod("call",
                    String.class, String.class, String.class, String.class, Bundle.class);
            return (Bundle) call29.invoke(provider, safePackage, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException unavailable) {
            // Fall through.
        }
        // API 24–28: call(authority, method, arg, extras)
        Method callLegacy = provider.getClass().getMethod("call",
                String.class, String.class, String.class, Bundle.class);
        return (Bundle) callLegacy.invoke(provider, authority, method, arg, extras);
    }

    static int packageInfoSignatureFlags() {
        return packageInfoSignatureFlags(Build.VERSION.SDK_INT);
    }

    static int packageInfoSignatureFlags(int sdkInt) {
        return sdkInt >= 28 ? GET_SIGNING_CERTIFICATES : GET_SIGNATURES;
    }

    static String signingDigestFromPackageInfo(Object packageInfo) throws Exception {
        return signingDigestFromPackageInfo(packageInfo, Build.VERSION.SDK_INT);
    }

    static String signingDigestFromPackageInfo(Object packageInfo, int sdkInt) throws Exception {
        if (packageInfo == null) return "";
        byte[] certBytes = null;
        if (sdkInt >= 28 && packageInfo instanceof PackageInfo) {
            Signature[] signers = Api28.getSigningCertificates((PackageInfo) packageInfo);
            if (signers != null && signers.length > 0 && signers[0] != null) {
                certBytes = signers[0].toByteArray();
            }
        }
        if (certBytes == null && sdkInt >= 28) {
            certBytes = extractSignerBytesReflective(packageInfo, "signingInfo");
        }
        if (certBytes == null) {
            certBytes = extractLegacySignatureBytes(packageInfo);
        }
        if (certBytes == null || certBytes.length == 0) return "";
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(certBytes);
        StringBuilder sb = new StringBuilder("sha256:");
        for (byte b : hash) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    private static byte[] extractSignerBytesReflective(Object packageInfo, String fieldName)
            throws Exception {
        Field field;
        try {
            field = packageInfo.getClass().getField(fieldName);
        } catch (NoSuchFieldException unavailable) {
            return null;
        }
        Object signingInfo = field.get(packageInfo);
        if (signingInfo == null) return null;
        Method getSigners = signingInfo.getClass().getMethod("getApkContentsSigners");
        Object[] signers = (Object[]) getSigners.invoke(signingInfo);
        if (signers == null || signers.length == 0 || signers[0] == null) return null;
        return (byte[]) signers[0].getClass().getMethod("toByteArray").invoke(signers[0]);
    }

    @SuppressWarnings("deprecation")
    private static byte[] extractLegacySignatureBytes(Object packageInfo) throws Exception {
        if (packageInfo instanceof PackageInfo) {
            Signature[] signatures = ((PackageInfo) packageInfo).signatures;
            if (signatures != null && signatures.length > 0 && signatures[0] != null) {
                return signatures[0].toByteArray();
            }
            return null;
        }
        Field field;
        try {
            field = packageInfo.getClass().getField("signatures");
        } catch (NoSuchFieldException unavailable) {
            return null;
        }
        Object signaturesObj = field.get(packageInfo);
        if (!(signaturesObj instanceof Object[])) return null;
        Object[] signatures = (Object[]) signaturesObj;
        if (signatures.length == 0 || signatures[0] == null) return null;
        return (byte[]) signatures[0].getClass().getMethod("toByteArray").invoke(signatures[0]);
    }

    static long getVersionCode(PackageInfo packageInfo) {
        if (Build.VERSION.SDK_INT >= 28) {
            return Api28.getLongVersionCode(packageInfo);
        }
        return getLegacyVersionCode(packageInfo);
    }

    @SuppressWarnings("deprecation")
    private static long getLegacyVersionCode(PackageInfo packageInfo) {
        return packageInfo.versionCode;
    }

    static String base64UrlNoPadding(byte[] input) {
        if (input == null || input.length == 0) return "";
        int outLen = ((input.length * 4) + 2) / 3;
        char[] out = new char[outLen];
        int i = 0;
        int o = 0;
        while (i < input.length) {
            int b0 = input[i++] & 0xff;
            int b1 = i < input.length ? (input[i++] & 0xff) : -1;
            int b2 = i < input.length ? (input[i++] & 0xff) : -1;
            out[o++] = BASE64_URL[b0 >>> 2];
            out[o++] = BASE64_URL[((b0 & 0x03) << 4) | (b1 >= 0 ? (b1 >>> 4) : 0)];
            if (b1 >= 0) {
                out[o++] = BASE64_URL[((b1 & 0x0f) << 2) | (b2 >= 0 ? (b2 >>> 6) : 0)];
            }
            if (b2 >= 0) {
                out[o++] = BASE64_URL[b2 & 0x3f];
            }
        }
        return new String(out, 0, o);
    }
}
