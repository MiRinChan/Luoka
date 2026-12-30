package io.github.libreluoka.server;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified in-memory exact-identity durable grant store and permission-gate policy.
 *
 * <p>Reads are lock-free against an immutable copy-on-write snapshot so Binder threads
 * never block on persistence I/O. Mutations are serialized and publish a new snapshot
 * atomically. Unknown modes and flags always fail closed.
 */
final class GrantStore implements DurableGrantController.RuntimeSnapshot {
    // Decision constants (must match libreluoka/permission_gate.hpp).
    static final int DECISION_ALLOWED = 0;
    static final int DECISION_DENIED = 1;
    static final int DECISION_HIDDEN = 2;
    static final int DECISION_ALLOWED_ONE_TIME = 3;
    static final int DECISION_UNKNOWN_DENIED = 4;

    // Manager getFlagsForUid/updateFlagsForUid wire bits (distinct from GrantRecord.FLAG_*).
    static final int MANAGER_WIRE_FLAG_UNKNOWN = 0;
    static final int MANAGER_WIRE_FLAG_ALLOWED = 2;
    static final int MANAGER_WIRE_FLAG_DENIED = 4;
    static final int MANAGER_WIRE_FLAG_HIDDEN = 8;

    private final Object writeLock = new Object();
    private volatile Map<String, GrantRecord> snapshot = Collections.emptyMap();

    static boolean isValidServerMode(int serverMode) {
        return serverMode == GrantRecord.MODE_SHELL
                || serverMode == GrantRecord.MODE_ROOT
                || serverMode == GrantRecord.MODE_MODULE;
    }

    static boolean isAllowedDecision(int decision) {
        return decision == DECISION_ALLOWED || decision == DECISION_ALLOWED_ONE_TIME;
    }

    static int managerWireFlagFromDecision(int decision) {
        if (decision == DECISION_ALLOWED || decision == DECISION_ALLOWED_ONE_TIME) {
            return MANAGER_WIRE_FLAG_ALLOWED;
        }
        if (decision == DECISION_DENIED) {
            return MANAGER_WIRE_FLAG_DENIED;
        }
        if (decision == DECISION_HIDDEN) {
            return MANAGER_WIRE_FLAG_HIDDEN;
        }
        return MANAGER_WIRE_FLAG_UNKNOWN;
    }

    static int grantFlagsFromManagerWire(int wireValue) {
        if ((wireValue & MANAGER_WIRE_FLAG_HIDDEN) != 0) return GrantRecord.FLAG_HIDDEN;
        if ((wireValue & MANAGER_WIRE_FLAG_DENIED) != 0) return GrantRecord.FLAG_DENIED;
        if ((wireValue & MANAGER_WIRE_FLAG_ALLOWED) != 0) return GrantRecord.FLAG_ALLOWED;
        return GrantRecord.FLAG_DENIED;
    }

    void loadAll(List<GrantRecord> records) {
        synchronized (writeLock) {
            Map<String, GrantRecord> next = new HashMap<>();
            if (records != null) {
                for (GrantRecord record : records) {
                    if (record == null || !record.isDurable()
                            || !isValidServerMode(record.serverMode)) {
                        continue;
                    }
                    next.put(record.key(), record);
                }
            }
            snapshot = Collections.unmodifiableMap(next);
        }
    }

    static void validateReplaceForUidMode(int userId, int uid, int serverMode,
            List<GrantRecord> replacements) {
        if (!isValidServerMode(serverMode)) {
            throw new IllegalArgumentException("unknown server mode: " + serverMode);
        }
        if (replacements == null) {
            throw new IllegalArgumentException("replacements must not be null");
        }
        for (GrantRecord record : replacements) {
            if (record == null || record.userId != userId || record.uid != uid
                    || record.serverMode != serverMode || !record.isDurable()) {
                throw new IllegalArgumentException("grant replacement scope mismatch");
            }
            if (record.packageName.isEmpty() || record.signingDigest.isEmpty()) {
                throw new IllegalArgumentException(
                        "durable grants require package and signing identity");
            }
        }
    }

    static void validateExact(GrantRecord replacement) {
        if (replacement == null || !replacement.isDurable()
                || !isValidServerMode(replacement.serverMode)
                || replacement.packageName.isEmpty()
                || replacement.signingDigest.isEmpty()) {
            throw new IllegalArgumentException("exact durable grant identity is incomplete");
        }
    }

    int checkAttachPermission(int userId, int uid, String packageName, String signingDigest,
            int serverMode) {
        return checkAttachPermission(userId, uid, packageName, signingDigest, serverMode,
                System.currentTimeMillis());
    }

    int checkAttachPermission(int userId, int uid, String packageName, String signingDigest,
            int serverMode, long nowMillis) {
        if (!isValidServerMode(serverMode)) {
            return DECISION_UNKNOWN_DENIED;
        }
        String key = GrantRecord.keyOf(userId, uid, packageName, signingDigest, serverMode);
        GrantRecord record = snapshot.get(key);
        if (record == null) {
            return DECISION_UNKNOWN_DENIED;
        }
        switch (record.flags) {
            case GrantRecord.FLAG_ALLOWED:
                return DECISION_ALLOWED;
            case GrantRecord.FLAG_DENIED:
                return record.retryAfterMillis != 0 && nowMillis >= record.retryAfterMillis
                        ? DECISION_UNKNOWN_DENIED : DECISION_DENIED;
            case GrantRecord.FLAG_HIDDEN:
                return DECISION_HIDDEN;
            default:
                return DECISION_DENIED;
        }
    }

    @Override
    public void replaceForUidMode(int userId, int uid, int serverMode,
            List<GrantRecord> replacements) {
        validateReplaceForUidMode(userId, uid, serverMode, replacements);
        synchronized (writeLock) {
            Map<String, GrantRecord> next = new HashMap<>(snapshot);
            next.values().removeIf(record -> record.userId == userId
                    && record.uid == uid
                    && record.serverMode == serverMode);
            for (GrantRecord record : replacements) {
                next.put(record.key(), record);
            }
            snapshot = Collections.unmodifiableMap(next);
        }
    }

    @Override
    public void updateExact(GrantRecord replacement) {
        if (replacement == null || !replacement.isDurable()
                || !isValidServerMode(replacement.serverMode)) {
            return;
        }
        synchronized (writeLock) {
            Map<String, GrantRecord> next = new HashMap<>(snapshot);
            next.put(replacement.key(), replacement);
            snapshot = Collections.unmodifiableMap(next);
        }
    }

    @Override
    public void removePackage(int userId, int uid, String packageName) {
        String target = packageName != null ? packageName : "";
        synchronized (writeLock) {
            Map<String, GrantRecord> next = new HashMap<>(snapshot);
            boolean changed = next.values().removeIf(record -> record.userId == userId
                    && record.uid == uid
                    && record.packageName.equals(target));
            if (changed) {
                snapshot = Collections.unmodifiableMap(next);
            }
        }
    }

    int size() {
        return snapshot.size();
    }

    Collection<GrantRecord> snapshotRecords() {
        return snapshot.values();
    }
}
