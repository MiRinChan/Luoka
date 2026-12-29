package io.github.libreluoka.server;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Thread-safe registry of attached client processes keyed by exact {@code uid:pid}.
 *
 * <p>Enforces exact identity matching on re-attach, registers death notifications before
 * publishing the live record, and tears down owned child processes and pending permission
 * requests on retirement.
 */
final class ClientRegistry<C> {
    interface DeathLinker<C> {
        Object linkToDeath(C callback, Runnable onDeath) throws Exception;

        void unlinkToDeath(C callback, Object token);
    }

    static final class RetiringException extends Exception {
        private static final long serialVersionUID = 1L;

        RetiringException(String message) {
            super(message);
        }
    }

    static final class ClientRecord<C> {
        final int uid;
        final int pid;
        final int userId;
        final String packageName;
        final String signingDigest;
        final int apiVersion;
        final C callback;
        final ClientGrantState grantState = new ClientGrantState();
        final PendingPermissionRequestStore pendingRequests;
        OwnedChildController.OwnerToken processOwner;
        Object deathToken;
        boolean retired;

        ClientRecord(int uid, int pid, int userId, String packageName, String signingDigest,
                int apiVersion, C callback, OwnedChildController.OwnerToken processOwner,
                PendingPermissionRequestStore pendingRequests) {
            this.uid = uid;
            this.pid = pid;
            this.userId = userId;
            this.packageName = packageName != null ? packageName : "";
            this.signingDigest = signingDigest != null ? signingDigest : "";
            this.apiVersion = apiVersion;
            this.callback = callback;
            this.processOwner = processOwner;
            this.pendingRequests = pendingRequests;
        }
    }

    static final class Registration<C> {
        final ClientRecord<C> record;
        final boolean created;

        Registration(ClientRecord<C> record, boolean created) {
            this.record = record;
            this.created = created;
        }
    }

    private final Map<String, ClientRecord<C>> clients = new ConcurrentHashMap<>();
    private final Object registrationLock = new Object();
    private final OwnedChildController remoteProcesses;
    private final DeathLinker<C> deathLinker;
    private final int maxPendingPerClient;
    private final LongSupplier timeoutNanosSupplier;
    private final LongSupplier clock;
    private final PendingPermissionRequestStore.Limiter globalLimiter;
    private final BiConsumer<Integer, Integer> onRetireHook;
    private final Consumer<String> logger;

    ClientRegistry(OwnedChildController remoteProcesses, DeathLinker<C> deathLinker,
            int maxPendingPerClient, LongSupplier timeoutNanosSupplier, LongSupplier clock,
            PendingPermissionRequestStore.Limiter globalLimiter,
            BiConsumer<Integer, Integer> onRetireHook, Consumer<String> logger) {
        this.remoteProcesses = remoteProcesses;
        this.deathLinker = deathLinker;
        this.maxPendingPerClient = maxPendingPerClient;
        this.timeoutNanosSupplier = timeoutNanosSupplier;
        this.clock = clock;
        this.globalLimiter = globalLimiter;
        this.onRetireHook = onRetireHook;
        this.logger = logger;
    }

    static String keyOf(int uid, int pid) {
        return uid + ":" + pid;
    }

    ClientRecord<C> findExact(int uid, int pid) {
        return clients.get(keyOf(uid, pid));
    }

    Collection<ClientRecord<C>> values() {
        return clients.values();
    }

    int size() {
        return clients.size();
    }

    Registration<C> register(int uid, int pid, int userId, String packageName,
            String signingDigest, int apiVersion, C callback)
            throws Exception {
        String normalizedPackage = packageName != null ? packageName : "";
        String normalizedDigest = signingDigest != null ? signingDigest : "";
        String key = keyOf(uid, pid);
        synchronized (registrationLock) {
            ClientRecord<C> existing = clients.get(key);
            if (existing != null) {
                synchronized (existing) {
                    if (existing.retired) {
                        throw new RetiringException("client is retiring during attach");
                    }
                    if (existing.userId != userId
                            || !existing.packageName.equals(normalizedPackage)
                            || !existing.signingDigest.equals(normalizedDigest)
                            || existing.apiVersion != apiVersion
                            || existing.callback != callback) {
                        throw new SecurityException("conflicting client attach for " + key);
                    }
                }
                return new Registration<>(existing, false);
            }
            PendingPermissionRequestStore pendingRequests = new PendingPermissionRequestStore(
                    maxPendingPerClient, timeoutNanosSupplier.getAsLong(),
                    clock::getAsLong, globalLimiter);
            ClientRecord<C> record = new ClientRecord<>(
                    uid, pid, userId, normalizedPackage, normalizedDigest, apiVersion, callback,
                    remoteProcesses.newOwner(), pendingRequests);
            Runnable onDeath = () -> {
                retire(record, false);
                if (logger != null) {
                    logger.accept("client died, removed record: " + key);
                    logger.accept("remote process cleanup reason=owner key=" + key
                            + " tracked=" + remoteProcesses.size()
                            + " completed=" + remoteProcesses.completedSize());
                }
            };

            synchronized (record) {
                try {
                    record.deathToken = deathLinker.linkToDeath(callback, onDeath);
                } catch (Exception error) {
                    retire(record, false);
                    if (logger != null) {
                        logger.accept("registerClient: linkToDeath failed for " + key
                                + ": " + error.getMessage());
                    }
                    throw error;
                }
                if (record.retired) {
                    throw new RetiringException("client callback died during attach");
                }
                clients.put(key, record);
            }
            if (logger != null) {
                logger.accept("registered client " + key + " pkg=" + record.packageName
                        + " apiVersion=" + apiVersion);
            }
            return new Registration<>(record, true);
        }
    }

    void retire(ClientRecord<C> record, boolean unlinkDeath) {
        if (record == null) return;
        String key = keyOf(record.uid, record.pid);
        OwnedChildController.OwnerToken owner;
        Object deathToken;
        synchronized (record) {
            if (record.retired) return;
            record.retired = true;
            owner = record.processOwner;
            record.processOwner = null;
            deathToken = record.deathToken;
            // Remove inside the record lock so a concurrent register() holding the same
            // lock either sees retired==true before publishing or publishes before we remove.
            clients.remove(key, record);
        }
        record.pendingRequests.retire();
        if (unlinkDeath && record.callback != null && deathToken != null) {
            try {
                deathLinker.unlinkToDeath(record.callback, deathToken);
            } catch (RuntimeException ignored) {
            }
        }
        try {
            remoteProcesses.cleanupOwner(owner);
        } catch (RuntimeException error) {
            if (logger != null) {
                logger.accept("client resource cleanup failed for " + key + ": "
                        + error.getMessage());
            }
        }
        if (onRetireHook != null) {
            onRetireHook.accept(record.uid, record.pid);
        }
    }
}
