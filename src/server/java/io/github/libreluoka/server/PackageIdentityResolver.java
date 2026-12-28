package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Resolves and verifies package ownership, signing certificate digests, and UID grant identities.
 */
final class PackageIdentityResolver {
    interface PackageSource {
        List<String> packagesForUid(int uid);

        String signingDigest(String packageName, int userId);

        int packageUid(String packageName, int userId) throws Exception;

        default String packageClasspath(String packageName, int userId) {
            return null;
        }
    }

    private final PackageSource source;
    private final Consumer<String> logger;

    PackageIdentityResolver(PackageSource source, Consumer<String> logger) {
        this.source = source;
        this.logger = logger;
    }

    List<String> packagesForUid(int uid) {
        List<String> packages = source.packagesForUid(uid);
        return packages != null ? packages : Collections.emptyList();
    }

    void verifyPackageBelongsToUid(String packageName, int uid) {
        if (packageName == null || packageName.isEmpty()) {
            throw new SecurityException("null/empty packageName in attach");
        }
        List<String> packages = source.packagesForUid(uid);
        if (packages == null) {
            throw new SecurityException("getPackagesForUid(" + uid + ") returned null");
        }
        for (String pkg : packages) {
            if (packageName.equals(pkg)) return;
        }
        throw new SecurityException("package " + packageName + " does not belong to uid " + uid);
    }

    String getSigningDigest(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) return "";
        String digest = source.signingDigest(packageName, userId);
        return digest != null ? digest : "";
    }

    String resolveVerifiedSigningDigest(String packageName, int uid, int userId) {
        if (packageName == null || packageName.isEmpty()) {
            throw new SecurityException("attach package is empty");
        }
        verifyPackageBelongsToUid(packageName, uid);
        String digest = getSigningDigest(packageName, userId);
        if (digest.isEmpty()) {
            throw new SecurityException("attach signing identity is unavailable");
        }
        return digest;
    }

    int getPackageUid(String packageName, int userId) throws Exception {
        if (packageName == null || packageName.isEmpty()) return -1;
        return source.packageUid(packageName, userId);
    }

    String getPackageClasspath(String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) return null;
        return source.packageClasspath(packageName, userId);
    }

    List<GrantRecord> resolveGrantRecordsForUid(int userId, int uid, int serverMode, int flags,
            Collection<? extends ClientRegistry.ClientRecord<?>> liveClients) {
        if (flags == GrantRecord.FLAG_ONE_TIME) {
            throw new IllegalArgumentException("one-time grants require an exact live identity");
        }
        LinkedHashMap<String, String> pkgDigests = new LinkedHashMap<>();

        // 1. Live clients for this uid take precedence over PackageManager lookup.
        if (liveClients != null) {
            for (ClientRegistry.ClientRecord<?> record : liveClients) {
                if (record.uid == uid && record.packageName != null
                        && !record.packageName.isEmpty()) {
                    pkgDigests.put(record.packageName,
                            record.signingDigest != null ? record.signingDigest : "");
                }
            }
        }

        // 2. PackageManager fallback for packages not already resolved.
        for (String pkg : packagesForUid(uid)) {
            if (pkg != null && !pkg.isEmpty() && !pkgDigests.containsKey(pkg)) {
                pkgDigests.put(pkg, getSigningDigest(pkg, userId));
            }
        }

        if (pkgDigests.isEmpty()) {
            throw new SecurityException("no verified package identity for uid=" + uid);
        }

        List<GrantRecord> records = new ArrayList<>();
        for (Map.Entry<String, String> entry : pkgDigests.entrySet()) {
            if (entry.getValue() == null || entry.getValue().isEmpty()) {
                throw new SecurityException("signing identity unavailable for " + entry.getKey());
            }
            records.add(new GrantRecord(userId, uid, entry.getKey(), entry.getValue(),
                    serverMode, flags));
        }
        return records;
    }

    int checkDecisionForUid(int userId, int uid, int serverMode,
            Collection<? extends ClientRegistry.ClientRecord<?>> liveClients,
            GrantStore grantStore) {
        if (liveClients != null) {
            for (ClientRegistry.ClientRecord<?> record : liveClients) {
                if (record.uid == uid && record.packageName != null
                        && !record.packageName.isEmpty()) {
                    int decision = grantStore.checkAttachPermission(userId, uid,
                            record.packageName,
                            record.signingDigest != null ? record.signingDigest : "",
                            serverMode);
                    if (decision != GrantStore.DECISION_UNKNOWN_DENIED) return decision;
                }
            }
        }
        for (String pkg : packagesForUid(uid)) {
            int decision = grantStore.checkAttachPermission(userId, uid, pkg,
                    getSigningDigest(pkg, userId), serverMode);
            if (decision != GrantStore.DECISION_UNKNOWN_DENIED) return decision;
        }
        return GrantStore.DECISION_UNKNOWN_DENIED;
    }

    boolean isCurrentGrantIdentity(GrantRecord record) {
        if (record == null || record.userId < 0 || record.uid < 0
                || record.uid / 100000 != record.userId) {
            return false;
        }
        if (record.packageName == null || record.packageName.isEmpty()
                || record.signingDigest == null || record.signingDigest.isEmpty()) {
            return false;
        }
        try {
            if (getPackageUid(record.packageName, record.userId) != record.uid) {
                return false;
            }
            String currentDigest = getSigningDigest(record.packageName, record.userId);
            return !currentDigest.isEmpty() && record.signingDigest.equals(currentDigest);
        } catch (Exception error) {
            if (logger != null) {
                logger.accept("discarding stale grant identity uid=" + record.uid
                        + " pkg=" + record.packageName + ": " + error.getMessage());
            }
            return false;
        }
    }

    void verifyExactGrantIdentity(int userId, int uid, String packageName, String signingDigest) {
        if (userId < 0 || uid < 0 || uid / 100000 != userId
                || packageName == null || packageName.isEmpty()
                || signingDigest == null || signingDigest.isEmpty()) {
            throw new SecurityException("invalid exact grant identity");
        }
        try {
            if (getPackageUid(packageName, userId) != uid
                    || !signingDigest.equals(getSigningDigest(packageName, userId))) {
                throw new SecurityException(
                        "grant identity no longer matches installed package");
            }
        } catch (SecurityException error) {
            throw error;
        } catch (Exception error) {
            throw new SecurityException("grant identity could not be verified", error);
        }
    }
}
