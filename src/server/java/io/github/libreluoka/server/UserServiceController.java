package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class UserServiceController<B, C, P> {
    enum State {
        STARTING,
        ALIVE,
        STALE,
        REMOVING
    }

    enum RetirementReason {
        START_TIMEOUT,
        VERSION_REPLACED,
        SERVICE_DIED,
        LAST_CONNECTION_DIED,
        LAUNCH_FAILED,
        REMOVED,
        OWNER_REVOKED,
        PACKAGE_REPLACED,
        SHUTDOWN,
        SCHEDULER_REJECTED
    }

    enum ReservationKind {
        CREATED,
        WAITING,
        PENDING,
        ALIVE,
        NOT_FOUND
    }

    static final class Key {
        final int userId;
        final int ownerUid;
        final int ownerAppId;
        final String packageName;
        final String serviceId;

        private Key(int userId, int ownerUid, String packageName, String serviceId) {
            this.userId = userId;
            this.ownerUid = ownerUid;
            this.ownerAppId = Math.floorMod(ownerUid, 100000);
            this.packageName = requireText(packageName, "packageName");
            this.serviceId = requireText(serviceId, "tag or className");
        }

        static Key of(int userId, int ownerUid, String packageName,
                String className, String tag) {
            String serviceId = tag != null && !tag.isEmpty() ? tag : className;
            return new Key(userId, ownerUid, packageName, serviceId);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return ownerAppId == key.ownerAppId
                    && packageName.equals(key.packageName)
                    && serviceId.equals(key.serviceId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(ownerAppId, packageName, serviceId);
        }

        private static String requireText(String value, String name) {
            if (value == null || value.isEmpty()) {
                throw new IllegalArgumentException(name + " must not be empty");
            }
            return value;
        }
    }

    static final class Cleanup<B, C, P> {
        final String token;
        final Key key;
        final State state;
        final RetirementReason reason;
        final int version;
        final boolean daemon;
        final B service;
        final P process;
        final List<C> connections;
        private final List<Runnable> deathUnlinks = new ArrayList<>();

        private Cleanup(String token, Key key, State state, RetirementReason reason,
                int version, boolean daemon, B service, P process, List<C> connections) {
            this.token = token;
            this.key = key;
            this.state = state;
            this.reason = reason;
            this.version = version;
            this.daemon = daemon;
            this.service = service;
            this.process = process;
            this.connections = connections;
        }

    }

    static final class Reservation<B, C, P> {
        final ReservationKind kind;
        final String token;
        final int version;
        final B service;
        final List<Cleanup<B, C, P>> cleanup;

        private Reservation(ReservationKind kind, String token, int version, B service,
                List<Cleanup<B, C, P>> cleanup) {
            this.kind = kind;
            this.token = token;
            this.version = version;
            this.service = service;
            this.cleanup = cleanup;
        }

    }

    static final class Attach<B, C> {
        final boolean accepted;
        final B service;
        final List<C> connections;

        private Attach(boolean accepted, B service, List<C> connections) {
            this.accepted = accepted;
            this.service = service;
            this.connections = connections;
        }

    }

    private final class Entry {
        final Key key;
        final String token;
        final int version;
        boolean daemon;
        final Set<C> connections = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<C, Runnable> deathUnlinks = new IdentityHashMap<>();
        final Map<C, Key> owners = new IdentityHashMap<>();
        // The service key is shared across profiles. While idle, keep the last
        // participant's exact identity for revocation without retaining its Binder.
        Key idleOwner;
        State state = State.STARTING;
        B service;
        P process;
        ScheduledFuture<?> timeout;

        Entry(Key key, String token, int version, boolean daemon, C connection) {
            this.key = key;
            this.token = token;
            this.version = version;
            this.daemon = daemon;
            addConnection(key, connection);
        }

        void addConnection(Key participant, C connection) {
            idleOwner = null;
            connections.add(connection);
            owners.put(connection, participant);
        }
    }

    private final ScheduledExecutorService scheduler;
    private final long startupTimeout;
    private final TimeUnit timeoutUnit;
    private final Consumer<Cleanup<B, C, P>> retirementSink;
    private final Predicate<B> binderAlive;
    private final Map<Key, Entry> entriesByKey = new HashMap<>();
    private final Map<String, Entry> entriesByToken = new HashMap<>();
    // A detached process is no longer bindable, but revocation must still
    // reach it while its asynchronous destroy callback is running.
    private final Map<Cleanup<B, C, P>, List<Key>> exiting = new IdentityHashMap<>();

    UserServiceController(ScheduledExecutorService scheduler, long startupTimeout,
            TimeUnit timeoutUnit, Consumer<Cleanup<B, C, P>> retirementSink) {
        this(scheduler, startupTimeout, timeoutUnit, retirementSink, b -> b != null);
    }

    UserServiceController(ScheduledExecutorService scheduler, long startupTimeout,
            TimeUnit timeoutUnit, Consumer<Cleanup<B, C, P>> retirementSink,
            Predicate<B> binderAlive) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        if (startupTimeout < 0) throw new IllegalArgumentException("startupTimeout < 0");
        this.startupTimeout = startupTimeout;
        this.timeoutUnit = Objects.requireNonNull(timeoutUnit, "timeoutUnit");
        this.retirementSink = Objects.requireNonNull(retirementSink, "retirementSink");
        this.binderAlive = Objects.requireNonNull(binderAlive, "binderAlive");
    }

    Reservation<B, C, P> reserve(Key key, String requestedToken, int version,
            boolean daemon, boolean noCreate, C connection) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(connection, "connection");
        final String token;
        Entry created;
        ScheduledFuture<?> retiredTimeout = null;
        List<Cleanup<B, C, P>> cleanup = new ArrayList<>();
        synchronized (this) {
            Entry existing = entriesByKey.get(key);
            if (noCreate) {
                if (existing != null && existing.state == State.ALIVE
                        && !binderAlive.test(existing.service)) {
                    retiredTimeout = existing.timeout;
                    cleanup.add(snapshotAndRemove(existing, State.STALE,
                            RetirementReason.SERVICE_DIED));
                    existing = null;
                }
                if (existing == null) {
                    token = null;
                    created = null;
                } else {
                    existing.addConnection(key, connection);
                    if (existing.state == State.STARTING) {
                        return reservation(ReservationKind.PENDING, existing,
                                Collections.emptyList());
                    }
                    return reservation(ReservationKind.ALIVE, existing,
                            Collections.emptyList());
                }
            } else {
                token = Key.requireText(requestedToken, "token");
                boolean existingDead = existing != null && existing.state == State.ALIVE
                        && !binderAlive.test(existing.service);
                if (existing != null && !existingDead && existing.version == version) {
                    existing.daemon = daemon;
                    existing.addConnection(key, connection);
                    ReservationKind kind = existing.state == State.ALIVE
                            ? ReservationKind.ALIVE : ReservationKind.WAITING;
                    return reservation(kind, existing, Collections.emptyList());
                }
                if (entriesByToken.containsKey(token)) {
                    throw new IllegalArgumentException("token is already reserved");
                }
                if (existing != null) {
                    retiredTimeout = existing.timeout;
                    cleanup.add(snapshotAndRemove(
                            existing,
                            existingDead ? State.STALE : State.REMOVING,
                            existingDead ? RetirementReason.SERVICE_DIED
                                    : RetirementReason.VERSION_REPLACED));
                }
                created = new Entry(key, token, version, daemon, connection);
                entriesByKey.put(key, created);
                entriesByToken.put(token, created);
            }
        }

        cancel(retiredTimeout);
        if (created == null) {
            publish(cleanup);
            return new Reservation<>(ReservationKind.NOT_FOUND, null, -1, null,
                    Collections.emptyList());
        }

        ScheduledFuture<?> timeout;
        try {
            timeout = scheduler.schedule(
                    () -> onStartupTimeout(token), startupTimeout, timeoutUnit);
        } catch (RejectedExecutionException error) {
            Cleanup<B, C, P> rejected = null;
            synchronized (this) {
                if (entriesByToken.get(token) == created) {
                    rejected = snapshotAndRemove(created, State.STALE,
                            RetirementReason.SCHEDULER_REJECTED);
                }
            }
            publish(cleanup);
            if (rejected != null) publish(rejected);
            throw error;
        }
        boolean cancelTimeout;
        synchronized (this) {
            Entry current = entriesByToken.get(token);
            if (current == created && current.state == State.STARTING) {
                current.timeout = timeout;
                cancelTimeout = false;
            } else {
                cancelTimeout = true;
            }
        }
        if (cancelTimeout) cancel(timeout);
        publish(cleanup);
        return reservation(ReservationKind.CREATED, created, Collections.emptyList());
    }

    synchronized boolean launched(String token, P process) {
        Objects.requireNonNull(process, "process");
        Entry entry = entriesByToken.get(token);
        if (entry == null || entry.state != State.STARTING || entry.process != null) {
            return false;
        }
        entry.process = process;
        return true;
    }

    boolean launchFailed(String token) {
        ScheduledFuture<?> timeout;
        Cleanup<B, C, P> cleanup;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            if (entry == null || entry.state != State.STARTING) return false;
            timeout = entry.timeout;
            cleanup = snapshotAndRemove(entry, State.STALE,
                    RetirementReason.LAUNCH_FAILED);
        }
        cancel(timeout);
        publish(cleanup);
        return true;
    }

    boolean serviceDied(String token, B service) {
        ScheduledFuture<?> timeout;
        Cleanup<B, C, P> cleanup;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            if (entry == null || entry.state != State.ALIVE || entry.service != service) {
                return false;
            }
            timeout = entry.timeout;
            cleanup = snapshotAndRemove(entry, State.STALE,
                    RetirementReason.SERVICE_DIED);
        }
        cancel(timeout);
        publish(cleanup);
        return true;
    }

    // A service may retire between reserve() and linkToDeath(). Keep each link with
    // its owning generation, even after the client stops receiving callbacks.
    void trackDeathLink(String token, C connection, Runnable unlink) {
        boolean retained;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            retained = entry != null && entry.owners.containsKey(connection)
                    && entry.deathUnlinks.putIfAbsent(connection, unlink) == null;
        }
        if (!retained) unlink.run();
    }

    boolean connectionDied(String token, C connection) {
        ScheduledFuture<?> timeout;
        Cleanup<B, C, P> cleanup;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            if (entry == null) return false;
            entry.deathUnlinks.remove(connection);
            boolean wasConnected = entry.connections.remove(connection);
            Key owner = entry.owners.remove(connection);
            if (!wasConnected && owner == null) return false;
            if (!entry.owners.isEmpty()) return false;
            entry.idleOwner = owner;
            if (entry.daemon) return false;
            timeout = entry.timeout;
            cleanup = snapshotAndRemove(entry, State.STALE,
                    RetirementReason.LAST_CONNECTION_DIED);
        }
        cancel(timeout);
        publish(cleanup);
        return true;
    }

    synchronized boolean disconnect(Key key, C connection) {
        Entry entry = entriesByKey.get(key);
        if (entry == null) return false;
        if (connection != null) {
            entry.connections.remove(connection);
        }
        return true;
    }

    boolean remove(Key key) {
        ScheduledFuture<?> timeout;
        Cleanup<B, C, P> cleanup;
        synchronized (this) {
            Entry entry = entriesByKey.get(key);
            if (entry == null) return false;
            timeout = entry.timeout;
            cleanup = snapshotAndRemove(entry, State.REMOVING,
                    RetirementReason.REMOVED);
        }
        cancel(timeout);
        publish(cleanup);
        return true;
    }

    int revokeOwner(int userId, int ownerUid) {
        return revokeParticipants(
                key -> key.userId == userId && key.ownerUid == ownerUid,
                RetirementReason.OWNER_REVOKED);
    }

    int revokeOwnerPackage(int userId, int ownerUid, String packageName) {
        Objects.requireNonNull(packageName, "packageName");
        return revokeParticipants(
                key -> key.userId == userId && key.ownerUid == ownerUid
                        && key.packageName.equals(packageName),
                RetirementReason.OWNER_REVOKED);
    }

    int packageReplaced(String packageName) {
        Objects.requireNonNull(packageName, "packageName");
        return retireMatching(
                key -> key.packageName.equals(packageName),
                RetirementReason.PACKAGE_REPLACED);
    }

    int shutdown() {
        return retireMatching(key -> true, RetirementReason.SHUTDOWN);
    }

    Attach<B, C> attach(String token, B service, Predicate<P> processMatches) {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(processMatches, "processMatches");
        ScheduledFuture<?> timeout;
        List<C> connections;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            if (entry == null || entry.state != State.STARTING || entry.process == null
                    || !processMatches.test(entry.process)) {
                return new Attach<>(false, null, Collections.emptyList());
            }
            entry.service = service;
            entry.state = State.ALIVE;
            timeout = entry.timeout;
            entry.timeout = null;
            connections = immutableCopy(entry.connections);
        }
        cancel(timeout);
        return new Attach<>(true, service, connections);
    }

    synchronized int size() {
        return entriesByKey.size();
    }

    synchronized State state(String token) {
        Entry entry = entriesByToken.get(token);
        return entry == null ? null : entry.state;
    }

    private void onStartupTimeout(String token) {
        Cleanup<B, C, P> cleanup;
        synchronized (this) {
            Entry entry = entriesByToken.get(token);
            if (entry == null || entry.state != State.STARTING) return;
            cleanup = snapshotAndRemove(entry, State.STALE,
                    RetirementReason.START_TIMEOUT);
        }
        publish(cleanup);
    }

    private Cleanup<B, C, P> snapshotAndRemove(
            Entry entry, State state, RetirementReason reason) {
        entry.state = state;
        entriesByKey.remove(entry.key, entry);
        entriesByToken.remove(entry.token, entry);
        Cleanup<B, C, P> cleanup = new Cleanup<>(entry.token, entry.key, state, reason, entry.version,
                entry.daemon, entry.service, entry.process, immutableCopy(entry.connections));
        cleanup.deathUnlinks.addAll(entry.deathUnlinks.values());
        if (entry.process != null && entry.service != null
                && UserServiceRetirementPolicy.isNormalExit(reason)) {
            List<Key> owners = new ArrayList<>(entry.owners.values());
            if (entry.idleOwner != null) owners.add(entry.idleOwner);
            exiting.put(cleanup, owners);
        }
        return cleanup;
    }

    synchronized boolean claimExit(Cleanup<B, C, P> cleanup) {
        return exiting.remove(cleanup) != null;
    }

    private void collectExiting(Predicate<Key> matches, RetirementReason reason,
            List<Cleanup<B, C, P>> cleanup) {
        exiting.entrySet().removeIf(exit -> {
            if (exit.getValue().stream().noneMatch(matches)) return false;
            Cleanup<B, C, P> old = exit.getKey();
            // Destroy and connection callbacks belong to the original cleanup.
            cleanup.add(new Cleanup<>(old.token, old.key, State.REMOVING, reason, old.version,
                    old.daemon, null, old.process, Collections.emptyList()));
            return true;
        });
    }

    private int retireMatching(
            Predicate<Key> matches, RetirementReason reason) {
        List<Cleanup<B, C, P>> cleanup = new ArrayList<>();
        List<ScheduledFuture<?>> timeouts = new ArrayList<>();
        synchronized (this) {
            collectExiting(matches, reason, cleanup);
            for (Entry entry : new ArrayList<>(entriesByKey.values())) {
                if (!matches.test(entry.key)) continue;
                cleanup.add(snapshotAndRemove(entry, State.REMOVING, reason));
                if (entry.timeout != null) timeouts.add(entry.timeout);
            }
        }
        for (ScheduledFuture<?> timeout : timeouts) cancel(timeout);
        publish(cleanup);
        return cleanup.size();
    }

    private int revokeParticipants(
            Predicate<Key> matches, RetirementReason reason) {
        List<Cleanup<B, C, P>> cleanup = new ArrayList<>();
        List<ScheduledFuture<?>> timeouts = new ArrayList<>();
        List<Runnable> unlinks = new ArrayList<>();
        int removed = 0;
        synchronized (this) {
            collectExiting(matches, reason, cleanup);
            for (Entry entry : new ArrayList<>(entriesByKey.values())) {
                List<C> revokedConnections = new ArrayList<>();
                for (Map.Entry<C, Key> owner : entry.owners.entrySet()) {
                    if (matches.test(owner.getValue())) {
                        revokedConnections.add(owner.getKey());
                    }
                }
                for (C connection : revokedConnections) {
                    Runnable unlink = entry.deathUnlinks.remove(connection);
                    if (unlink != null) unlinks.add(unlink);
                    entry.owners.remove(connection);
                    entry.connections.remove(connection);
                    removed++;
                }
                boolean idleRevoked = entry.idleOwner != null && matches.test(entry.idleOwner);
                if (idleRevoked) removed++;
                if (idleRevoked || (!revokedConnections.isEmpty() && entry.owners.isEmpty())) {
                    cleanup.add(snapshotAndRemove(entry, State.REMOVING, reason));
                    if (entry.timeout != null) timeouts.add(entry.timeout);
                }
            }
        }
        for (ScheduledFuture<?> timeout : timeouts) cancel(timeout);
        unlinks.forEach(Runnable::run);
        publish(cleanup);
        return removed;
    }

    private Reservation<B, C, P> reservation(ReservationKind kind, Entry entry,
            List<Cleanup<B, C, P>> cleanup) {
        return new Reservation<>(kind, entry.token, entry.version, entry.service, cleanup);
    }

    private static <T> List<T> immutableCopy(Set<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }

    private static void cancel(ScheduledFuture<?> timeout) {
        if (timeout != null) timeout.cancel(false);
    }

    private void publish(Cleanup<B, C, P> cleanup) {
        cleanup.deathUnlinks.forEach(Runnable::run);
        cleanup.deathUnlinks.clear();
        retirementSink.accept(cleanup);
    }

    private void publish(List<Cleanup<B, C, P>> cleanup) {
        for (Cleanup<B, C, P> retired : cleanup) publish(retired);
    }
}
