package io.github.libreluoka.server;

import android.content.pm.PackageInfo;
import android.os.IBinder;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Privileged PackageManager reflection helper for verifying package ownership,
 * signing certificates, APK classpaths, and installed manager identity.
 */
final class ServerPackageManager {
    private static Object cachedPackageManager;
    private static IBinder cachedPackageManagerBinder;

    private ServerPackageManager() {}

    static synchronized Object getPackageManager() throws Exception {
        if (cachedPackageManagerBinder == null || !cachedPackageManagerBinder.isBinderAlive()) {
            cachedPackageManager = null;
            cachedPackageManagerBinder = null;
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm.getMethod("getService", String.class)
                    .invoke(null, "package");
            if (binder == null || !binder.isBinderAlive()) {
                throw new IllegalStateException("package service unavailable");
            }
            Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
            cachedPackageManager = stub.getMethod("asInterface", IBinder.class)
                    .invoke(null, binder);
            cachedPackageManagerBinder = binder;
        }
        return cachedPackageManager;
    }

    static boolean isPackageServiceAvailable() {
        try {
            return getPackageManager() != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    static int getPackageUid(String packageName, int userId) throws Exception {
        Object pm = getPackageManager();
        try {
            Method getPackageUid = pm.getClass().getMethod("getPackageUid",
                    String.class, long.class, int.class);
            return (Integer) getPackageUid.invoke(pm, packageName, 0L, userId);
        } catch (NoSuchMethodException e) {
            Method getPackageUid = pm.getClass().getMethod("getPackageUid",
                    String.class, int.class, int.class);
            return (Integer) getPackageUid.invoke(pm, packageName, 0, userId);
        }
    }

    static List<String> packagesForUid(int uid, Consumer<String> logger) {
        try {
            Object pm = getPackageManager();
            Method getPackagesForUid = pm.getClass().getMethod("getPackagesForUid", int.class);
            String[] packages = (String[]) getPackagesForUid.invoke(pm, uid);
            if (packages == null) return Collections.emptyList();
            List<String> result = new ArrayList<>();
            for (String pkg : packages) {
                if (pkg != null && !pkg.isEmpty()) result.add(pkg);
            }
            return result;
        } catch (Exception error) {
            if (logger != null) {
                logger.accept("packagesForUid failed for uid=" + uid + ": " + error.getMessage());
            }
            return Collections.emptyList();
        }
    }

    static void verifyPackageBelongsToUid(String packageName, int uid) throws Exception {
        if (packageName == null || packageName.isEmpty()) {
            throw new SecurityException("null/empty packageName in attach");
        }
        Object pm = getPackageManager();
        Method getPackagesForUid = pm.getClass().getMethod("getPackagesForUid", int.class);
        String[] packages = (String[]) getPackagesForUid.invoke(pm, uid);
        if (packages == null) {
            throw new SecurityException("getPackagesForUid(" + uid + ") returned null");
        }
        for (String pkg : packages) {
            if (packageName.equals(pkg)) return;
        }
        throw new SecurityException("package " + packageName + " does not belong to uid " + uid);
    }

    static String resolveVerifiedSigningDigest(String packageName, int uid, int userId,
            Consumer<String> logger) throws Exception {
        if (packageName == null || packageName.isEmpty()) {
            throw new SecurityException("attach package is empty");
        }
        verifyPackageBelongsToUid(packageName, uid);
        String digest = getSigningDigest(packageName, userId, logger);
        if (digest.isEmpty()) {
            throw new SecurityException("attach signing identity is unavailable");
        }
        return digest;
    }

    static String getSigningDigest(String packageName, int userId, Consumer<String> logger) {
        try {
            Object packageInfo = getPackageInfo(
                    packageName, AndroidCompat.packageInfoSignatureFlags(), userId);
            return signingDigestFromPackageInfo(packageInfo);
        } catch (Exception e) {
            if (logger != null) {
                logger.accept("getSigningDigest failed for " + packageName + ": " + e.getMessage());
            }
            return "";
        }
    }

    static Object getPackageInfo(String packageName, int flags, int userId) throws Exception {
        Object pm = getPackageManager();
        try {
            // API 33+: getPackageInfo(String, long, int)
            Method getPackageInfo = pm.getClass().getMethod("getPackageInfo",
                    String.class, long.class, int.class);
            return getPackageInfo.invoke(pm, packageName, (long) flags, userId);
        } catch (NoSuchMethodException legacy) {
            // API 24–32: getPackageInfo(String, int, int)
            Method getPackageInfo = pm.getClass().getMethod("getPackageInfo",
                    String.class, int.class, int.class);
            return getPackageInfo.invoke(pm, packageName, flags, userId);
        }
    }

    static Object getApplicationInfo(String packageName, int flags, int userId) throws Exception {
        Object pm = getPackageManager();
        try {
            // API 33+: getApplicationInfo(String, long, int)
            Method getAppInfo = pm.getClass().getMethod("getApplicationInfo",
                    String.class, long.class, int.class);
            return getAppInfo.invoke(pm, packageName, (long) flags, userId);
        } catch (NoSuchMethodException legacy) {
            // API 24–32: getApplicationInfo(String, int, int)
            Method getAppInfo = pm.getClass().getMethod("getApplicationInfo",
                    String.class, int.class, int.class);
            return getAppInfo.invoke(pm, packageName, flags, userId);
        }
    }

    static String signingDigestFromPackageInfo(Object packageInfo) throws Exception {
        return AndroidCompat.signingDigestFromPackageInfo(packageInfo);
    }

    static ManagerIdentity.Resolved resolveInstalledManagerIdentity(String managerPackage)
            throws Exception {
        PackageInfo info = (PackageInfo) getPackageInfo(
                managerPackage, AndroidCompat.packageInfoSignatureFlags(), 0);
        if (info == null || info.applicationInfo == null) return null;
        return new ManagerIdentity.Resolved(info.applicationInfo.uid,
                signingDigestFromPackageInfo(info), info.firstInstallTime);
    }

    static String getPackageClasspath(String packageName, int userId, Consumer<String> logger) {
        try {
            Object appInfo = getApplicationInfo(packageName, 0, userId);
            if (appInfo == null) return null;
            String sourceDir = (String) appInfo.getClass().getField("sourceDir").get(appInfo);
            if (sourceDir == null || sourceDir.isEmpty()) return null;
            StringBuilder joined = new StringBuilder(sourceDir);
            String[] splitSourceDirs = (String[]) appInfo.getClass()
                    .getField("splitSourceDirs").get(appInfo);
            if (splitSourceDirs != null) {
                for (String split : splitSourceDirs) {
                    if (split != null && !split.isEmpty()) {
                        joined.append(File.pathSeparatorChar).append(split);
                    }
                }
            }
            return joined.toString();
        } catch (Exception e) {
            if (logger != null) {
                logger.accept("getPackageClasspath failed for " + packageName + " user=" + userId
                        + ": " + e.getMessage());
            }
            return null;
        }
    }
}
