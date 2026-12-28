package io.github.libreluoka.server;

import android.os.IBinder;

import java.io.File;
import java.lang.reflect.Method;
import java.security.MessageDigest;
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
            Object pm = getPackageManager();
            // PackageManager.GET_SIGNING_CERTIFICATES = 0x08000000
            long flags = 0x08000000L;
            Method getPackageInfo = pm.getClass().getMethod("getPackageInfo",
                    String.class, long.class, int.class);
            Object packageInfo = getPackageInfo.invoke(pm, packageName, flags, userId);
            return signingDigestFromPackageInfo(packageInfo);
        } catch (Exception e) {
            if (logger != null) {
                logger.accept("getSigningDigest failed for " + packageName + ": " + e.getMessage());
            }
            return "";
        }
    }

    static String signingDigestFromPackageInfo(Object packageInfo) throws Exception {
        if (packageInfo == null) return "";
        Object signingInfo = packageInfo.getClass().getField("signingInfo").get(packageInfo);
        if (signingInfo == null) return "";
        Method getSigners = signingInfo.getClass().getMethod("getApkContentsSigners");
        Object[] signers = (Object[]) getSigners.invoke(signingInfo);
        if (signers == null || signers.length == 0) return "";
        byte[] certBytes = (byte[]) signers[0].getClass()
                .getMethod("toByteArray").invoke(signers[0]);
        if (certBytes == null || certBytes.length == 0) return "";
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(certBytes);
        StringBuilder sb = new StringBuilder("sha256:");
        for (byte b : hash) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    static ManagerIdentity.Resolved resolveInstalledManagerIdentity(String managerPackage)
            throws Exception {
        Object pm = getPackageManager();
        Method getPackageInfo = pm.getClass().getMethod("getPackageInfo",
                String.class, long.class, int.class);
        android.content.pm.PackageInfo info = (android.content.pm.PackageInfo)
                getPackageInfo.invoke(pm, managerPackage, 0x08000000L, 0);
        if (info == null || info.applicationInfo == null) return null;
        return new ManagerIdentity.Resolved(info.applicationInfo.uid,
                signingDigestFromPackageInfo(info), info.firstInstallTime);
    }

    static String getPackageClasspath(String packageName, int userId, Consumer<String> logger) {
        try {
            Object pm = getPackageManager();
            Method getAppInfo = pm.getClass().getMethod("getApplicationInfo",
                    String.class, long.class, int.class);
            Object appInfo = getAppInfo.invoke(pm, packageName, 0L, userId);
            if (appInfo == null) return null;
            String sourceDir = (String) appInfo.getClass().getField("sourceDir").get(appInfo);
            if (sourceDir == null || sourceDir.isEmpty()) return null;
            List<String> paths = new ArrayList<>();
            paths.add(sourceDir);
            String[] splitSourceDirs = (String[]) appInfo.getClass()
                    .getField("splitSourceDirs").get(appInfo);
            if (splitSourceDirs != null) {
                for (String split : splitSourceDirs) {
                    if (split != null && !split.isEmpty()) paths.add(split);
                }
            }
            return String.join(File.pathSeparator, paths);
        } catch (Exception e) {
            if (logger != null) {
                logger.accept("getPackageClasspath failed for " + packageName + " user=" + userId
                        + ": " + e.getMessage());
            }
            return null;
        }
    }
}
