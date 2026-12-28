package io.github.libreluoka.server;

// Delivers the server IBinder to client ShizukuProviders across Android users via
// IActivityManager.getContentProviderExternal and ContentProvider.call("sendBinder").

import android.content.AttributionSource;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class LibreLuokaProviderDelivery {
    private static final String TAG = "LibreLuokaProviderDelivery";
    
    private static final String BINDER_EXTRA_KEY = "moe.shizuku.privileged.api.intent.extra.BINDER";
    private static final String API_V23_PERMISSION = "moe.shizuku.manager.permission.API_V23";
    private static final String V3_SUPPORT_META_DATA = "moe.shizuku.client.V3_SUPPORT";
    private static final String SHIZUKU_PROVIDER_CLASS = "rikka.shizuku.ShizukuProvider";
    private static final String SHIZUKU_AUTHORITY_SUFFIX = ".shizuku";
    // GET_PROVIDERS (0x8) | GET_META_DATA (0x80) | GET_PERMISSIONS (0x1000)
    private static final int PACKAGE_SCAN_FLAGS = 0x1088;

    private static final ConcurrentHashMap<Integer, UserProviderSnapshot> sUserProviderCache =
            new ConcurrentHashMap<>();

    private static final class UserProviderSnapshot {
        static final UserProviderSnapshot EMPTY = new UserProviderSnapshot(
                Collections.emptySet(),
                Collections.emptySet(),
                Collections.emptyMap(),
                Collections.emptyMap());

        final Set<String> compatiblePackages;
        final Set<String> compatibleAuthorities;
        final Map<String, String> packageByAuthority;
        final Map<String, String> primaryAuthorityByPackage;

        UserProviderSnapshot(
                Set<String> compatiblePackages,
                Set<String> compatibleAuthorities,
                Map<String, String> packageByAuthority,
                Map<String, String> primaryAuthorityByPackage) {
            this.compatiblePackages = compatiblePackages;
            this.compatibleAuthorities = compatibleAuthorities;
            this.packageByAuthority = packageByAuthority;
            this.primaryAuthorityByPackage = primaryAuthorityByPackage;
        }
    }
    
    // Provider delivery helper that accepts authority, userId, callingPackage, and IBinder serverBinder.
    public static boolean deliverToAuthority(Object activityService, IBinder serverBinder, 
            String authority, int userId) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Object provider = null;
            IBinder token = new Binder();
            try {
                provider = getContentProvider(activityService, authority, userId, token);
                if (provider == null) {
                    // Provider registration can lag behind system_server restart.
                    if (attempt == 0) {
                        sleepBeforeRetry();
                        continue;
                    }
                    return false;
                }
                sendBinder(provider, authority, serverBinder);
                log("sendBinder OK to " + authority + " user=" + userId
                        + (attempt > 0 ? " (retry)" : ""));
                return true;
            } catch (Exception e) {
                log("sendBinder failed to " + authority + " user=" + userId
                        + " attempt=" + attempt + ": " + e.getMessage());
                if (attempt != 0 || !isDeadProviderFailure(e)) {
                    return false;
                }
                String packageName = resolvePackageForAuthority(authority, userId);
                if (packageName.isEmpty() || !forceStopPackage(packageName, userId)) {
                    return false;
                }
                sleepBeforeRetry();
            } finally {
                try {
                    removeContentProvider(activityService, authority, token);
                } catch (Exception e) {
                    log("remove provider failed for " + authority + " user="
                            + userId + ": " + e.getMessage());
                }
            }
        }
        return false;
    }
    
    // Get content provider from activity service.
    public static Object getContentProvider(Object activityService, String authority,
            int userId) throws Exception {
        return getContentProvider(activityService, authority, userId, new Binder());
    }

    public static Object getContentProvider(Object activityService, String authority,
            int userId, IBinder token) throws Exception {
        // IActivityManager.getContentProviderExternal(authority, userId, token, callingPkg)
        Class<?> iamClass = Class.forName("android.app.IActivityManager$Stub");
        Object iam = iamClass.getMethod("asInterface", IBinder.class)
                .invoke(null, (IBinder) activityService);

        Method gcp = iam.getClass().getMethod("getContentProviderExternal",
                String.class, int.class, IBinder.class, String.class);
        Object holder = gcp.invoke(iam, authority, userId, token, "com.android.shell");
        if (holder == null) {
            return null;
        }
        // holder.provider
        return holder.getClass().getField("provider").get(holder);
    }
    
    // Send binder to provider via sendBinder call.
    public static void sendBinder(Object provider, String authority, IBinder binder)
            throws Exception {
        // Build extras with BinderContainer
        Class<?> containerClass = Class.forName("moe.shizuku.api.BinderContainer");
        Object container = containerClass.getConstructor(IBinder.class).newInstance(binder);
        Bundle extras = new Bundle();
        extras.putParcelable(BINDER_EXTRA_KEY, (android.os.Parcelable) container);

        // Build AttributionSource for Shell
        AttributionSource attrSource = new AttributionSource.Builder(Process.myUid())
                .setPackageName("com.android.shell")
                .build();

        // Try both call signatures: newer AttributionSource-based and older String-based.
        Bundle result = callProvider(provider, authority, attrSource, "sendBinder", null, extras);
        if (result == null) {
            log("sendBinder to " + authority + " returned null result");
        }
    }

    // Call a content provider method, trying both new (AttributionSource) and
    // old (String) signatures. Some providers only implement the old signature.
    public static Bundle callProvider(Object provider, String authority,
            AttributionSource attrSource, String method, String arg, Bundle extras)
            throws Exception {
        // Try new-style call(AttributionSource, String, String, String, Bundle).
        try {
            Method callMethod = provider.getClass().getMethod("call",
                    AttributionSource.class, String.class, String.class,
                    String.class, Bundle.class);
            return (Bundle) callMethod.invoke(provider, attrSource, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException e) {
            // Fall back to old-style call(String, String, String, Bundle).
            Method callMethod = provider.getClass().getMethod("call",
                    String.class, String.class, String.class, Bundle.class);
            return (Bundle) callMethod.invoke(provider, authority, method, arg, extras);
        }
    }
    
    // Remove content provider reference.
    public static void removeContentProvider(Object activityService, String authority) 
            throws Exception {
        removeContentProvider(activityService, authority, new Binder());
    }

    public static void removeContentProvider(Object activityService, String authority,
            IBinder token) throws Exception {
        Class<?> iamClass = Class.forName("android.app.IActivityManager$Stub");
        Object iam = iamClass.getMethod("asInterface", IBinder.class)
                .invoke(null, (IBinder) activityService);
        try {
            Method remove = iam.getClass().getMethod("removeContentProviderExternal",
                    String.class, IBinder.class);
            remove.invoke(iam, authority, token);
        } catch (NoSuchMethodException e) {
            Method remove = iam.getClass().getMethod("removeContentProviderExternal",
                    String.class, int.class);
            remove.invoke(iam, authority, Process.myUid());
        }
    }
    
    // Recover the owning package from a "<pkg>.shizuku" authority. Mirrors the
    // host-tested protocol::package_from_authority helper.
    public static String protocolPackageFromAuthority(String authority) {
        final String suffix = ".shizuku";
        if (authority == null || authority.length() <= suffix.length()) return "";
        if (!authority.endsWith(suffix)) return "";
        return authority.substring(0, authority.length() - suffix.length());
    }
    
    // Enumerate all Android user ids via IUserManager.getUsers, falling
    // back to user 0 if the enumeration is unavailable.
    public static List<Integer> getUserIds() {
        List<Integer> ids = new ArrayList<>();
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder umBinder = (IBinder) sm.getMethod("getService", String.class)
                    .invoke(null, "user");
            if (umBinder != null) {
                Class<?> stub = Class.forName("android.os.IUserManager$Stub");
                Object um = stub.getMethod("asInterface", IBinder.class)
                        .invoke(null, umBinder);
                List<?> users = null;
                // API 30+: getUsers(boolean excludePartial, boolean excludeDying,
                // boolean excludePreCreated)
                try {
                    Method getUsers = um.getClass().getMethod("getUsers",
                            boolean.class, boolean.class, boolean.class);
                    users = (List<?>) getUsers.invoke(um, true, true, true);
                } catch (NoSuchMethodException e) {
                    // Older: getUsers(boolean excludeDying)
                    Method getUsers = um.getClass().getMethod("getUsers", boolean.class);
                    users = (List<?>) getUsers.invoke(um, true);
                }
                if (users != null) {
                    for (Object userInfo : users) {
                        try {
                            int id = userInfo.getClass().getField("id").getInt(userInfo);
                            ids.add(id);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception e) {
            log("getUserIds failed, falling back to user 0: " + e.getMessage());
        }
        if (ids.isEmpty()) {
            ids.add(0);
        }
        return ids;
    }
    
    // Scan installed packages declaring API_V23 or exposing a compatible ShizukuProvider.
    public static Set<String> scanApiV23Packages(int userId) {
        return new LinkedHashSet<>(scanUserPackages(userId).compatiblePackages);
    }

    // Scan for compatible ShizukuProvider authorities across semicolon-separated authority lists,
    // explicit ShizukuProvider / V3_SUPPORT metadata, and API_V23 ".shizuku" providers.
    public static Set<String> scanCompatibleProviderAuthorities(int userId) {
        return new LinkedHashSet<>(scanUserPackages(userId).compatibleAuthorities);
    }

    public static String resolveProviderAuthorityForPackage(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) {
            return SHIZUKU_AUTHORITY_SUFFIX;
        }
        UserProviderSnapshot snapshot = sUserProviderCache.get(userId);
        if (snapshot != null) {
            String cached = snapshot.primaryAuthorityByPackage.get(packageName);
            if (cached != null && !cached.isEmpty()) {
                return cached;
            }
        }
        snapshot = scanUserPackages(userId);
        String scanned = snapshot.primaryAuthorityByPackage.get(packageName);
        if (scanned != null && !scanned.isEmpty()) {
            return scanned;
        }
        return packageName + SHIZUKU_AUTHORITY_SUFFIX;
    }

    static String resolvePackageForAuthority(String authority, int userId) {
        if (authority != null && !authority.isEmpty()) {
            UserProviderSnapshot snapshot = sUserProviderCache.get(userId);
            if (snapshot != null) {
                String cached = snapshot.packageByAuthority.get(authority);
                if (cached != null && !cached.isEmpty()) {
                    return cached;
                }
            }
            String fallback = protocolPackageFromAuthority(authority);
            if (!fallback.isEmpty()) {
                return fallback;
            }
            if (snapshot == null) {
                String scanned = scanUserPackages(userId).packageByAuthority.get(authority);
                if (scanned != null && !scanned.isEmpty()) {
                    return scanned;
                }
            }
            return "";
        }
        return protocolPackageFromAuthority(authority);
    }

    private static UserProviderSnapshot scanUserPackages(int userId) {
        try {
            List<?> packages = getInstalledPackagesWithPermissionsAndProviders(userId);
            LinkedHashSet<String> compatiblePackages = new LinkedHashSet<>();
            LinkedHashSet<String> compatibleAuthorities = new LinkedHashSet<>();
            Map<String, String> packageByAuthority = new HashMap<>();
            Map<String, String> primaryAuthorityByPackage = new HashMap<>();

            for (Object pkgInfo : packages) {
                if (pkgInfo == null) continue;
                String packageName;
                try {
                    packageName = (String) pkgInfo.getClass().getField("packageName")
                            .get(pkgInfo);
                } catch (Exception ignored) {
                    continue;
                }
                if (packageName == null || packageName.isEmpty()) continue;

                boolean hasApiV23 = false;
                try {
                    hasApiV23 = hasApiV23Permission(pkgInfo);
                } catch (Exception ignored) {
                }

                List<String> pkgAuthorities = collectCompatibleProviderAuthorities(
                        pkgInfo, hasApiV23);
                if (hasApiV23 || !pkgAuthorities.isEmpty()) {
                    compatiblePackages.add(packageName);
                }
                if (!pkgAuthorities.isEmpty()) {
                    String defaultAuthority = packageName + SHIZUKU_AUTHORITY_SUFFIX;
                    String primaryAuthority = pkgAuthorities.contains(defaultAuthority)
                            ? defaultAuthority : pkgAuthorities.get(0);
                    primaryAuthorityByPackage.put(packageName, primaryAuthority);
                    for (String authority : pkgAuthorities) {
                        compatibleAuthorities.add(authority);
                        packageByAuthority.put(authority, packageName);
                    }
                }
            }

            UserProviderSnapshot snapshot = new UserProviderSnapshot(
                    Collections.unmodifiableSet(compatiblePackages),
                    Collections.unmodifiableSet(compatibleAuthorities),
                    Collections.unmodifiableMap(packageByAuthority),
                    Collections.unmodifiableMap(primaryAuthorityByPackage));
            sUserProviderCache.put(userId, snapshot);
            return snapshot;
        } catch (Exception e) {
            log("scanUserPackages failed for user=" + userId + ": " + e.getMessage());
            UserProviderSnapshot existing = sUserProviderCache.get(userId);
            return existing != null ? existing : UserProviderSnapshot.EMPTY;
        }
    }

    private static List<?> getInstalledPackagesWithPermissionsAndProviders(int userId)
            throws Exception {
        Object pm = getPackageManager();
        Object parceledList;
        // GET_PROVIDERS (0x8) | GET_META_DATA (0x80) | GET_PERMISSIONS (0x1000)
        try {
            Method getInstalled = pm.getClass().getMethod("getInstalledPackages",
                    long.class, int.class);
            parceledList = getInstalled.invoke(pm, (long) PACKAGE_SCAN_FLAGS, userId);
        } catch (NoSuchMethodException e) {
            Method getInstalled = pm.getClass().getMethod("getInstalledPackages",
                    int.class, int.class);
            parceledList = getInstalled.invoke(pm, PACKAGE_SCAN_FLAGS, userId);
        }
        if (parceledList == null) return Collections.emptyList();
        List<?> packages = (List<?>) parceledList.getClass()
                .getMethod("getList").invoke(parceledList);
        return packages != null ? packages : Collections.emptyList();
    }

    private static boolean hasApiV23Permission(Object pkgInfo) throws Exception {
        String[] requestedPermissions = (String[]) pkgInfo.getClass()
                .getField("requestedPermissions").get(pkgInfo);
        if (requestedPermissions == null) return false;
        for (String perm : requestedPermissions) {
            if (API_V23_PERMISSION.equals(perm)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> collectCompatibleProviderAuthorities(
            Object packageInfo, boolean hasApiV23) {
        Object providersObj;
        try {
            providersObj = packageInfo.getClass().getField("providers").get(packageInfo);
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        if (!(providersObj instanceof Object[])) {
            return Collections.emptyList();
        }
        LinkedHashSet<String> matched = new LinkedHashSet<>();
        for (Object provider : (Object[]) providersObj) {
            if (provider == null) continue;
            try {
                boolean exported = provider.getClass().getField("exported").getBoolean(provider);
                if (!exported) continue;

                String declaredAuthority = (String) provider.getClass()
                        .getField("authority").get(provider);
                if (declaredAuthority == null || declaredAuthority.isEmpty()) continue;

                List<String> allTokens = new ArrayList<>();
                List<String> shizukuTokens = new ArrayList<>();
                for (String rawToken : declaredAuthority.split(";")) {
                    String token = rawToken.trim();
                    if (token.isEmpty()) continue;
                    allTokens.add(token);
                    if (token.endsWith(SHIZUKU_AUTHORITY_SUFFIX)) {
                        shizukuTokens.add(token);
                    }
                }
                if (allTokens.isEmpty()) continue;

                String providerName = null;
                try {
                    providerName = (String) provider.getClass().getField("name").get(provider);
                } catch (Exception ignored) {
                }
                boolean explicitProvider = SHIZUKU_PROVIDER_CLASS.equals(providerName)
                        || hasV3SupportMetaData(provider);
                boolean permissionShizukuProvider = hasApiV23 && !shizukuTokens.isEmpty();
                if (!explicitProvider && !permissionShizukuProvider) {
                    continue;
                }

                if (!shizukuTokens.isEmpty()) {
                    matched.addAll(shizukuTokens);
                } else {
                    matched.addAll(allTokens);
                }
            } catch (Exception ignored) {
            }
        }
        return matched.isEmpty() ? Collections.emptyList() : new ArrayList<>(matched);
    }

    @SuppressWarnings("deprecation")
    private static boolean hasV3SupportMetaData(Object provider) {
        try {
            Object metaObj = provider.getClass().getField("metaData").get(provider);
            if (!(metaObj instanceof Bundle)) return false;
            Bundle metaData = (Bundle) metaObj;
            if (!metaData.containsKey(V3_SUPPORT_META_DATA)) return false;
            return isTruthyMetaDataValue(metaData.get(V3_SUPPORT_META_DATA));
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isTruthyMetaDataValue(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof Number) {
            return ((Number) value).intValue() != 0;
        }
        if (value instanceof CharSequence) {
            String text = value.toString().trim();
            return "true".equalsIgnoreCase(text) || "1".equals(text);
        }
        return false;
    }

    public static List<Integer> discoverUsersAndProviders() {
        return getUserIds();
    }

    // Force stop a package in a specific user.
    public static boolean forceStopPackage(String packageName, int userId) {
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            IBinder activityBinder = (IBinder) serviceManager
                    .getMethod("getService", String.class)
                    .invoke(null, "activity");
            Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
            Object activityManager = stub.getMethod("asInterface", IBinder.class)
                    .invoke(null, activityBinder);
            Method forceStop = activityManager.getClass().getMethod(
                    "forceStopPackage", String.class, int.class);
            forceStop.invoke(activityManager, packageName, userId);
            log("forceStopPackage " + packageName + " user=" + userId);
            return true;
        } catch (Exception e) {
            log("forceStopPackage failed for " + packageName + " user=" + userId
                    + ": " + e.getMessage());
            return false;
        }
    }

    private static void sleepBeforeRetry() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while retrying provider delivery",
                    interrupted);
        }
    }
    
    private static boolean isDeadProviderFailure(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof android.os.DeadObjectException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }
    
    // Get package manager instance.
    private static Object getPackageManager() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder pmBinder = (IBinder) sm.getMethod("getService", String.class)
                .invoke(null, "package");
        Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
        return stub.getMethod("asInterface", IBinder.class).invoke(null, pmBinder);
    }
    
    private static void log(String msg) {
        System.out.println(TAG + ": " + msg);
    }
}
