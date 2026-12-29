package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class UserServiceControllerTest {
    private static final class FakeBinder {
        boolean alive = true;
    }
    private static final class FakeConnection {}
    private static final class FakeProcess {}

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        atomicReservationPreventsDuplicateStarts();
        noCreateWaitsForStartingAndReusesAliveBinder();
        versionMismatchRetiresOldBeforeNewReservation();
        startupTimeoutRetiresWithoutHoldingTheControllerLock();
        attachAndServiceDeathUseExactTokenAndBinderIdentity();
        connectionDeathRetiresOnlyTheLastNonDaemonConnection();
        idleDaemonRemainsRevocableByItsLastParticipant();
        detachedProcessesRemainRevocableOnlyUntilTheirExitDeadline();
        disconnectedNonDaemonRetiresWhenItsOwnerDies();
        reboundNonDaemonSurvivesOldOwnerDeath();
        sharedServiceTracksEveryParticipantForRevocation();
        explicitRemovalOwnerRevocationPackageReplacementAndShutdownReturnSnapshots();
        launchFailureRetiresTheReservation();
        schedulerRejectionRollsBackTheReservation();
        duplicateReplacementTokenDoesNotRetireTheCurrentService();
        replacementCleanupIsNotLostWhenSchedulingFails();
        daemonFlagMutatesOnRebindWithoutAffectingNoCreatePeek();
        deadAliveBinderIsRetiredAndReplacedOrOmittedOnPeek();
        removeAndDisconnectReportRecordExistence();
    }

    private static void idleDaemonRemainsRevocableByItsLastParticipant() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key main = UserServiceController.Key.of(
                    0, 12345, "daemon.app", "Service", null);
            UserServiceController.Key work = UserServiceController.Key.of(
                    10, 1012345, "daemon.app", "Service", null);
            FakeConnection first = new FakeConnection();
            FakeConnection second = new FakeConnection();
            FakeProcess process = new FakeProcess();
            controller.reserve(main, "idle", 1, true, false, first);
            controller.launched("idle", process);
            controller.attach("idle", new FakeBinder(), p -> p == process);
            controller.connectionDied("idle", first);
            check(controller.reserve(work, "another", 1, true, false, second).kind
                            == UserServiceController.ReservationKind.ALIVE,
                    "a previously idle daemon should be reusable");
            check(controller.revokeOwner(0, 12345) == 0 && retired.isEmpty(),
                    "the previous owner must not retire another profile's live binding");
            controller.connectionDied("idle", second);
            check(controller.revokeOwner(0, 12345) == 0
                            && controller.revokeOwnerPackage(10, 1012345, "other.app") == 0
                            && retired.isEmpty(),
                    "idle revocation must match the last participant's profile and package");
            check(controller.revokeOwnerPackage(10, 1012345, "daemon.app") == 1,
                    "a daemon must remain revocable after its client exits");
            check(controller.size() == 0 && retired.size() == 1
                            && retired.get(0).process == process && retired.get(0).connections.isEmpty()
                            && retired.get(0).reason == UserServiceController.RetirementReason.OWNER_REVOKED,
                    "idle daemon revocation must return its process without dead callbacks");
            check(controller.revokeOwner(10, 1012345) == 0, "revocation must be idempotent");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void detachedProcessesRemainRevocableOnlyUntilTheirExitDeadline() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "exit.app", "TestService", null);
            FakeConnection client = new FakeConnection();
            FakeProcess old = new FakeProcess();
            controller.reserve(key, "old", 1, false, false, client);
            controller.launched("old", old);
            controller.attach("old", new FakeBinder(), p -> p == old);
            check(controller.connectionDied("old", client), "last connection should retire");
            check(controller.size() == 0, "an exiting service must not be bindable");

            controller.revokeOwnerPackage(0, 12345, "different.app");
            controller.revokeOwner(10, 1012345);
            check(retired.size() == 1, "unrelated revocations must not shorten cleanup");
            controller.revokeOwnerPackage(0, 12345, "exit.app");
            check(retired.size() == 2 && retired.get(1).process == old
                            && retired.get(1).reason == UserServiceController.RetirementReason.OWNER_REVOKED,
                    "revocation must reach a detached process before its deadline");
            check(retired.get(1).service == null && retired.get(1).connections.isEmpty(),
                    "escalation must not repeat Binder or connection callbacks");
            check(!controller.claimExit(retired.get(0)), "late timer must not terminate twice");

            FakeProcess replacement = new FakeProcess();
            controller.reserve(key, "replacement", 1, false, false, new FakeConnection());
            controller.launched("replacement", replacement);
            controller.attach("replacement", new FakeBinder(), p -> p == replacement);
            controller.remove(key);
            check(controller.claimExit(retired.get(2)), "deadline must claim an unresponsive group");
            check(!controller.claimExit(retired.get(2)), "deadline must be idempotent");
            controller.shutdown();
            check(retired.size() == 3, "shutdown must ignore a group already claimed for exit");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void atomicReservationPreventsDuplicateStarts() throws Exception {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> timedOut =
                    Collections.synchronizedList(new ArrayList<>());
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, timedOut::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    10, 1012345, "example.app", "example.Service", "worker");

            int threadCount = 16;
            CountDownLatch ready = new CountDownLatch(threadCount);
            CountDownLatch start = new CountDownLatch(1);
            List<UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess>>
                    reservations = Collections.synchronizedList(new ArrayList<>());
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                final int index = i;
                Thread thread = new Thread(() -> {
                    ready.countDown();
                    await(start);
                    reservations.add(controller.reserve(
                            key, "token-" + index, 7, false, false, new FakeConnection()));
                });
                threads.add(thread);
                thread.start();
            }
            check(ready.await(5, TimeUnit.SECONDS), "reservation threads must become ready");
            start.countDown();
            for (Thread thread : threads) thread.join();

            long created = reservations.stream()
                    .filter(result -> result.kind
                            == UserServiceController.ReservationKind.CREATED)
                    .count();
            long waiting = reservations.stream()
                    .filter(result -> result.kind
                            == UserServiceController.ReservationKind.WAITING)
                    .count();
            check(created == 1, "exactly one caller must reserve the process launch");
            check(waiting == threadCount - 1,
                    "all other callers must join the existing start");
            check(controller.size() == 1, "one logical service must be registered");

            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> first =
                    reservations.stream()
                            .filter(result -> result.kind
                                    == UserServiceController.ReservationKind.CREATED)
                            .findFirst()
                            .orElseThrow(AssertionError::new);
            FakeBinder binder = new FakeBinder();
            FakeProcess process = new FakeProcess();
            check(controller.launched(first.token, process), "launch must publish expected process");
            UserServiceController.Attach<FakeBinder, FakeConnection> attached =
                    controller.attach(first.token, binder, candidate -> candidate == process);
            check(attached.accepted, "reserved service must attach");
            check(attached.connections.size() == threadCount,
                    "attach must snapshot every concurrent connection");
            check(timedOut.isEmpty(), "an attached service must not time out");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void noCreateWaitsForStartingAndReusesAliveBinder() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    controller(scheduler);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "example.app", "example.Service", null);
            FakeConnection firstConnection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "starting", 3, true, false, firstConnection);

            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess>
                    startingPeek = controller.reserve(
                            key, null, 3, true, true, new FakeConnection());
            check(startingPeek.kind == UserServiceController.ReservationKind.PENDING,
                    "noCreate must report a starting service as pending");
            check(startingPeek.version == 3 && startingPeek.service == null,
                    "a pending noCreate must retain identity without exposing a binder");

            FakeBinder binder = new FakeBinder();
            FakeProcess process = new FakeProcess();
            check(controller.launched(created.token, process), "launch must publish process");
            UserServiceController.Attach<FakeBinder, FakeConnection> attach =
                    controller.attach(created.token, binder, candidate -> candidate == process);
            check(attach.connections.size() == 2,
                    "pending noCreate must receive the eventual connected callback");

            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> livePeek =
                    controller.reserve(key, null, 99, false, true, new FakeConnection());
            check(livePeek.kind == UserServiceController.ReservationKind.ALIVE,
                    "noCreate must reuse an alive service");
            check(livePeek.service == binder, "noCreate must return the live binder");
            check(livePeek.version == 3, "noCreate must report the running version");

            UserServiceController.Key otherOwner = UserServiceController.Key.of(
                    0, 12346, "example.app", "example.Service", null);
            check(controller.reserve(otherOwner, null, 3, true, true,
                    new FakeConnection()).kind
                    == UserServiceController.ReservationKind.NOT_FOUND,
                    "a different owner uid must not observe the service");
            UserServiceController.Key otherUser = UserServiceController.Key.of(
                    10, 1012345, "example.app", "example.Service", null);
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess>
                    crossUserPeek = controller.reserve(
                            otherUser, null, 3, true, true, new FakeConnection());
            check(crossUserPeek.kind == UserServiceController.ReservationKind.ALIVE
                            && crossUserPeek.service == binder,
                    "the same appId and package must share a service across Android users");
            check(key.equals(otherUser) && key.hashCode() == otherUser.hashCode(),
                    "cross-user service keys must preserve map identity");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void versionMismatchRetiresOldBeforeNewReservation() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>>
                    retired = new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "example.app", "example.Service", "worker");
            FakeConnection oldConnection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> old =
                    controller.reserve(key, "old", 1, false, false, oldConnection);
            FakeProcess oldProcess = new FakeProcess();
            check(controller.launched(old.token, oldProcess),
                    "reserved launch must accept its process handle");
            FakeBinder oldBinder = new FakeBinder();
            check(controller.attach(old.token, oldBinder,
                    candidate -> candidate == oldProcess).accepted,
                    "old version must attach before replacement");

            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> replacement =
                    controller.reserve(key, "new", 2, false, false, new FakeConnection());
            check(replacement.kind == UserServiceController.ReservationKind.CREATED,
                    "a version mismatch must reserve a new process");
            check(replacement.token.equals("new"), "replacement must use its new token");
            check(replacement.cleanup.isEmpty(),
                    "reservation must not duplicate cleanup through its return value");
            check(retired.size() == 1,
                    "replacement must publish the old resources through the cleanup sink");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> cleanup =
                    retired.get(0);
            check(cleanup.state == UserServiceController.State.REMOVING,
                    "version replacement must move the old record through REMOVING");
            check(cleanup.reason == UserServiceController.RetirementReason.VERSION_REPLACED,
                    "cleanup must preserve the replacement reason");
            check(cleanup.service == oldBinder && cleanup.process == oldProcess,
                    "cleanup must own the old binder and process handles");
            check(cleanup.connections.size() == 1
                            && cleanup.connections.get(0) == oldConnection,
                    "cleanup must snapshot the old connections");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void startupTimeoutRetiresWithoutHoldingTheControllerLock()
            throws Exception {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            CountDownLatch retired = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<UserServiceController<FakeBinder, FakeConnection, FakeProcess>>
                    controllerRef = new AtomicReference<>();
            AtomicReference<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>>
                    cleanupRef = new AtomicReference<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(scheduler, 20, TimeUnit.MILLISECONDS, cleanup -> {
                        cleanupRef.set(cleanup);
                        CountDownLatch observerDone = new CountDownLatch(1);
                        Thread observer = new Thread(() -> {
                            controllerRef.get().size();
                            observerDone.countDown();
                        });
                        observer.setDaemon(true);
                        observer.start();
                        try {
                            if (!observerDone.await(2, TimeUnit.SECONDS)) {
                                failure.set(new AssertionError(
                                        "retirement listener ran while controller lock was held"));
                            }
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            failure.set(error);
                        } finally {
                            retired.countDown();
                        }
                    });
            controllerRef.set(controller);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "timeout.app", "timeout.Service", null);
            FakeConnection connection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> reservation =
                    controller.reserve(key, "timeout", 1, true, false, connection);
            FakeProcess process = new FakeProcess();
            check(controller.launched(reservation.token, process),
                    "starting service must retain its process handle");

            check(retired.await(5, TimeUnit.SECONDS), "startup timeout must fire");
            if (failure.get() != null) throw new AssertionError(failure.get());
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> cleanup =
                    cleanupRef.get();
            check(cleanup.state == UserServiceController.State.STALE,
                    "timed out service must become stale");
            check(cleanup.reason == UserServiceController.RetirementReason.START_TIMEOUT,
                    "timeout snapshot must identify its cause");
            check(cleanup.process == process && cleanup.connections.get(0) == connection,
                    "timeout snapshot must own all resources for outside-lock cleanup");
            check(controller.size() == 0, "timed out reservation must leave the registry");

            boolean immutable = false;
            try {
                cleanup.connections.clear();
            } catch (UnsupportedOperationException expected) {
                immutable = true;
            }
            check(immutable, "cleanup connections must be an immutable snapshot");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void attachAndServiceDeathUseExactTokenAndBinderIdentity()
            throws Exception {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            CountDownLatch unexpectedTimeout = new CountDownLatch(1);
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(scheduler, 30, TimeUnit.MILLISECONDS,
                            cleanup -> {
                                retired.add(cleanup);
                                unexpectedTimeout.countDown();
                            });
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "death.app", "death.Service", null);
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> reservation =
                    controller.reserve(key, "live", 1, true, false, new FakeConnection());
            FakeBinder binder = new FakeBinder();
            FakeProcess process = new FakeProcess();
            check(!controller.attach("wrong-token", binder,
                    candidate -> candidate == process).accepted,
                    "attach must reject an unknown token");
            check(!controller.attach(reservation.token, binder,
                    candidate -> candidate == process).accepted,
                    "attach must reject before the expected process is published");
            check(controller.launched(reservation.token, process),
                    "launch must publish the expected process");
            check(!controller.attach(reservation.token, binder,
                    candidate -> false).accepted,
                    "attach must reject a different caller process");
            check(controller.attach(reservation.token, binder,
                    candidate -> candidate == process).accepted,
                    "attach must accept the exact token and process");
            check(!unexpectedTimeout.await(100, TimeUnit.MILLISECONDS),
                    "attach must cancel its startup timeout");
            check(controller.state(reservation.token) == UserServiceController.State.ALIVE,
                    "attached service must be alive");

            check(!controller.serviceDied(reservation.token, new FakeBinder()),
                    "a stale binder-death callback must not retire the live service");
            check(controller.serviceDied(reservation.token, binder),
                    "the exact binder death must retire the service");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> cleanup =
                    retired.get(0);
            check(cleanup.state == UserServiceController.State.STALE
                            && cleanup.reason
                                    == UserServiceController.RetirementReason.SERVICE_DIED,
                    "the exact binder death must produce a stale cleanup snapshot");
            check(!controller.serviceDied(reservation.token, binder),
                    "service death cleanup must be idempotent");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void connectionDeathRetiresOnlyTheLastNonDaemonConnection() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "connection.app", "connection.Service", null);
            FakeConnection first = new FakeConnection();
            FakeConnection second = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "non-daemon", 1, false, false, first);
            controller.reserve(key, "ignored", 1, false, false, second);
            FakeBinder binder = new FakeBinder();
            FakeProcess process = new FakeProcess();
            check(controller.launched(created.token, process), "launch must publish process");
            check(controller.attach(created.token, binder,
                    candidate -> candidate == process).accepted,
                    "non-daemon service must attach");

            check(!controller.connectionDied(created.token, new FakeConnection()),
                    "unknown connection death must not alter the record");
            check(!controller.connectionDied(created.token, first),
                    "non-daemon service must survive while one connection remains");
            check(controller.state(created.token) == UserServiceController.State.ALIVE,
                    "service with a remaining connection must stay alive");
            check(controller.connectionDied(created.token, second),
                    "last connection death must report retirement");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> cleanup =
                    retired.get(0);
            check(cleanup.reason
                            == UserServiceController.RetirementReason.LAST_CONNECTION_DIED,
                    "last non-daemon connection death must retire the service");
            check(cleanup.state == UserServiceController.State.STALE,
                    "connection-death retirement must be a stale transition");
            check(cleanup.connections.isEmpty(),
                    "dead connections must not be returned for callbacks");

            UserServiceController.Key daemonKey = UserServiceController.Key.of(
                    0, 12345, "connection.app", "daemon.Service", null);
            FakeConnection daemonConnection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> daemon =
                    controller.reserve(daemonKey, "daemon", 1, true, false, daemonConnection);
            FakeProcess daemonProcess = new FakeProcess();
            check(controller.launched(daemon.token, daemonProcess), "daemon launch must publish");
            controller.attach(daemon.token, new FakeBinder(),
                    candidate -> candidate == daemonProcess);
            check(!controller.connectionDied(daemon.token, daemonConnection),
                    "daemon service must survive its last connection death");
            check(controller.state(daemon.token) == UserServiceController.State.ALIVE,
                    "daemon service without connections must remain alive");

            FakeConnection explicit = new FakeConnection();
            controller.reserve(daemonKey, "ignored", 1, true, false, explicit);
            check(controller.disconnect(daemonKey, explicit),
                    "explicit unbind must report that the service record existed");
            check(controller.disconnect(daemonKey, explicit),
                    "repeated unbind must still report that the daemon record exists");
            check(controller.remove(daemonKey),
                    "removing daemon after unbind must succeed");
            check(retired.get(1).connections.isEmpty(),
                    "explicit unbind must detach its callback before removal");
            check(!controller.disconnect(daemonKey, explicit),
                    "unbind after removal must report missing record");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void disconnectedNonDaemonRetiresWhenItsOwnerDies() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "detached.app", "detached.Service", null);
            FakeConnection connection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "detached", 1, false, false, connection);
            FakeProcess process = new FakeProcess();
            check(controller.launched(created.token, process), "launch must publish process");
            check(controller.attach(created.token, new FakeBinder(),
                    candidate -> candidate == process).accepted,
                    "non-daemon service must attach");

            check(controller.disconnect(key, connection), "unbind must disconnect the callback");
            check(controller.connectionDied(created.token, connection),
                    "detached owner's death must retire a non-daemon service");
            check(controller.size() == 0 && retired.size() == 1,
                    "detached owner death must publish exactly one cleanup");
            check(retired.get(0).reason
                            == UserServiceController.RetirementReason.LAST_CONNECTION_DIED,
                    "detached owner death used the wrong retirement reason");
            check(retired.get(0).connections.isEmpty(),
                    "an explicitly disconnected callback must not receive died()");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void reboundNonDaemonSurvivesOldOwnerDeath() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "rebound.app", "rebound.Service", null);
            FakeConnection oldConnection = new FakeConnection();
            FakeConnection newConnection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "rebound", 1, false, false, oldConnection);
            FakeProcess process = new FakeProcess();
            controller.launched(created.token, process);
            controller.attach(created.token, new FakeBinder(), candidate -> candidate == process);
            check(controller.disconnect(key, oldConnection), "old connection must unbind");
            controller.reserve(key, "ignored", 1, false, false, newConnection);

            check(!controller.connectionDied(created.token, oldConnection),
                    "old owner death must not retire a rebound service");
            check(controller.state(created.token) == UserServiceController.State.ALIVE,
                    "rebound service must remain alive for the new owner");
            check(controller.connectionDied(created.token, newConnection),
                    "new last owner death must retire the service");
            check(retired.size() == 1, "rebound service must retire exactly once");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void explicitRemovalOwnerRevocationPackageReplacementAndShutdownReturnSnapshots() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key explicitlyRemoved = UserServiceController.Key.of(
                    0, 11001, "remove.app", "RemoveService", null);
            controller.reserve(explicitlyRemoved, "remove", 1, true, false,
                    new FakeConnection());
            check(controller.remove(explicitlyRemoved),
                    "explicit remove must match the service");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> removed =
                    retired.get(0);
            check(removed.state == UserServiceController.State.REMOVING
                            && removed.reason == UserServiceController.RetirementReason.REMOVED,
                    "explicit remove must return a REMOVING snapshot");
            check(!controller.remove(explicitlyRemoved),
                    "explicit remove must be idempotent");

            UserServiceController.Key revoked = UserServiceController.Key.of(
                    0, 12001, "shared.app", "RevokedService", null);
            UserServiceController.Key samePackageOtherOwner = UserServiceController.Key.of(
                    0, 12002, "shared.app", "OtherOwnerService", null);
            UserServiceController.Key sameAppOtherUser = UserServiceController.Key.of(
                    10, 1012001, "shared.app", "OtherUserService", null);
            controller.reserve(revoked, "revoked", 1, true, false, new FakeConnection());
            controller.reserve(samePackageOtherOwner, "other-owner", 1, true, false,
                    new FakeConnection());
            controller.reserve(sameAppOtherUser, "other-user", 1, true, false,
                    new FakeConnection());

            check(controller.revokeOwner(0, 12001) == 1,
                    "owner revoke must match one exact owner");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> ownerCleanup =
                    retired.get(1);
            check(ownerCleanup.key.equals(revoked)
                            && ownerCleanup.reason
                                    == UserServiceController.RetirementReason.OWNER_REVOKED,
                    "owner revoke must be qualified by both user and uid");

            check(controller.packageReplaced("shared.app") == 2,
                    "package replacement must retire shared services across users");
            check(controller.state("other-owner") == null
                            && controller.state("other-user") == null,
                    "package replacement must not leave another user's shared code alive");
            check(retired.size() == 4
                            && retired.get(2).reason
                                    == UserServiceController.RetirementReason.PACKAGE_REPLACED
                            && retired.get(3).reason
                                    == UserServiceController.RetirementReason.PACKAGE_REPLACED,
                    "package replacement must publish both cleanup snapshots");

            check(controller.shutdown() == 0, "no service should remain after replacement");
            check(controller.shutdown() == 0 && controller.size() == 0,
                    "shutdown must be idempotent");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void sharedServiceTracksEveryParticipantForRevocation() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key owner = UserServiceController.Key.of(
                    0, 12345, "shared.app", "shared.Service", null);
            UserServiceController.Key work = UserServiceController.Key.of(
                    10, 1012345, "shared.app", "shared.Service", null);
            FakeConnection ownerConnection = new FakeConnection();
            FakeConnection workConnection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(owner, "shared-participants", 1, true, false,
                            ownerConnection);
            FakeProcess process = new FakeProcess();
            check(controller.launched(created.token, process), "shared launch must publish");
            check(controller.attach(created.token, new FakeBinder(),
                    candidate -> candidate == process).accepted, "shared service must attach");
            check(controller.reserve(work, "ignored", 1, true, false, workConnection).kind
                            == UserServiceController.ReservationKind.ALIVE,
                    "work profile must join the shared service");

            List<String> unlinked = new ArrayList<>();
            controller.trackDeathLink(created.token, ownerConnection, () -> unlinked.add("owner"));
            controller.trackDeathLink(created.token, workConnection, () -> unlinked.add("work"));
            check(controller.revokeOwner(10, 1012345) == 1,
                    "work-profile revoke must remove its participant");
            check(unlinked.equals(List.of("work")), "only the revoked link must be removed");
            check(controller.state(created.token) == UserServiceController.State.ALIVE,
                    "work-profile revoke must preserve another authorized participant");
            check(retired.isEmpty(),
                    "work-profile revoke must not retire the shared service for its owner");
            check(controller.disconnect(work, workConnection),
                    "shared record still exists while the primary owner remains");

            check(controller.revokeOwner(0, 12345) == 1,
                    "last participant revoke must be recorded");
            check(controller.state(created.token) == null && retired.size() == 1,
                    "last participant revoke must retire the shared service");
            check(unlinked.equals(List.of("work", "owner")), "last link not removed");
            check(retired.get(0).connections.isEmpty(),
                    "revoked participants must not remain in cleanup callbacks");
            check(retired.get(0).reason
                            == UserServiceController.RetirementReason.OWNER_REVOKED,
                    "last participant revoke used the wrong retirement reason");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void launchFailureRetiresTheReservation() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "launch.app", "launch.Service", null);
            FakeConnection connection = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "launch-failed", 1, true, false, connection);
            check(controller.launchFailed(created.token),
                    "launch failure must match the starting reservation");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> cleanup =
                    retired.get(0);
            check(cleanup.state == UserServiceController.State.STALE
                            && cleanup.reason
                                    == UserServiceController.RetirementReason.LAUNCH_FAILED,
                    "launch failure must retire its starting reservation");
            check(cleanup.connections.get(0) == connection,
                    "launch failure must return pending connections for cleanup");
            check(!controller.launchFailed(created.token),
                    "stale launch failure callback must be idempotent");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void schedulerRejectionRollsBackTheReservation() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        scheduler.shutdownNow();
        List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> cleanup =
                new ArrayList<>();
        UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, cleanup::add);
        UserServiceController.Key key = UserServiceController.Key.of(
                0, 12345, "scheduler.app", "scheduler.Service", null);
        boolean rejected = false;
        try {
            controller.reserve(key, "rejected", 1, true, false, new FakeConnection());
        } catch (RejectedExecutionException expected) {
            rejected = true;
        }
        check(rejected, "a stopped scheduler must reject a reservation");
        check(controller.size() == 0, "scheduler rejection must roll back the reservation");
        check(cleanup.size() == 1
                        && cleanup.get(0).reason
                                == UserServiceController.RetirementReason.SCHEDULER_REJECTED,
                "scheduler rejection must publish the rolled-back resources");
    }

    private static void duplicateReplacementTokenDoesNotRetireTheCurrentService() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    controller(scheduler);
            UserServiceController.Key first = UserServiceController.Key.of(
                    0, 12345, "token.app", "FirstService", null);
            UserServiceController.Key second = UserServiceController.Key.of(
                    0, 12345, "token.app", "SecondService", null);
            controller.reserve(first, "first-token", 1, true, false, new FakeConnection());
            controller.reserve(second, "used-token", 1, true, false, new FakeConnection());

            boolean rejected = false;
            try {
                controller.reserve(first, "used-token", 2, true, false,
                        new FakeConnection());
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check(rejected, "replacement must reject a token owned by another service");
            check(controller.size() == 2
                            && controller.state("first-token")
                                    == UserServiceController.State.STARTING,
                    "token validation must happen before retiring the current version");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void replacementCleanupIsNotLostWhenSchedulingFails() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> cleanup =
                new ArrayList<>();
        UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, cleanup::add);
        UserServiceController.Key key = UserServiceController.Key.of(
                0, 12345, "replacement.app", "replacement.Service", null);
        UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> old =
                controller.reserve(key, "old-replacement", 1, true, false,
                        new FakeConnection());
        FakeBinder oldBinder = new FakeBinder();
        FakeProcess oldProcess = new FakeProcess();
        check(controller.launched(old.token, oldProcess), "old launch must publish process");
        controller.attach(old.token, oldBinder, candidate -> candidate == oldProcess);
        scheduler.shutdownNow();

        try {
            controller.reserve(key, "failed-replacement", 2, true, false,
                    new FakeConnection());
            throw new AssertionError("stopped scheduler must reject replacement");
        } catch (RejectedExecutionException expected) {
            // Expected after both detached records have been handed to the listener.
        }
        check(cleanup.size() == 2,
                "scheduler failure must publish both old and replacement cleanup");
        check(cleanup.get(0).reason
                        == UserServiceController.RetirementReason.VERSION_REPLACED
                        && cleanup.get(0).service == oldBinder,
                "the replaced live service must not leak when scheduling fails");
        check(cleanup.get(1).reason
                        == UserServiceController.RetirementReason.SCHEDULER_REJECTED,
                "the failed replacement reservation must also be released");
        check(controller.size() == 0, "failed replacement must leave no stale record");
    }

    private static void daemonFlagMutatesOnRebindWithoutAffectingNoCreatePeek() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);

            // Daemon -> non-daemon on rebind (noCreate peek must not alter daemon).
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "daemon.app", "MutatingService", "worker");
            FakeConnection first = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> created =
                    controller.reserve(key, "daemon-init", 1, true, false, first);
            FakeProcess process = new FakeProcess();
            FakeBinder binder = new FakeBinder();
            check(controller.launched(created.token, process), "initial launch must publish");
            check(controller.attach(created.token, binder, candidate -> candidate == process)
                    .accepted, "initial service must attach");
            check(!controller.connectionDied(created.token, first),
                    "daemon service must survive initial connection death");

            FakeConnection peekConn = new FakeConnection();
            check(controller.reserve(key, null, 1, false, true, peekConn).kind
                            == UserServiceController.ReservationKind.ALIVE,
                    "noCreate peek must find the alive daemon service");
            check(!controller.connectionDied(created.token, peekConn),
                    "noCreate peek with daemon=false must not clear the daemon flag");

            FakeConnection nonDaemonRebind = new FakeConnection();
            check(controller.reserve(key, "rebind-nondaemon", 1, false, false,
                            nonDaemonRebind).kind == UserServiceController.ReservationKind.ALIVE,
                    "same-version rebind must reuse the alive service");
            check(controller.connectionDied(created.token, nonDaemonRebind),
                    "rebind with daemon=false must allow last connection death to retire service");
            check(retired.size() == 1
                            && retired.get(0).reason
                                    == UserServiceController.RetirementReason.LAST_CONNECTION_DIED
                            && !retired.get(0).daemon,
                    "retired snapshot must reflect updated daemon=false state");

            // Non-daemon -> daemon on rebind.
            UserServiceController.Key promoteKey = UserServiceController.Key.of(
                    0, 12345, "daemon.app", "PromoteService", "worker");
            FakeConnection initialNonDaemon = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> promoted =
                    controller.reserve(promoteKey, "nondaemon-init", 1, false, false,
                            initialNonDaemon);
            FakeProcess promoteProcess = new FakeProcess();
            check(controller.launched(promoted.token, promoteProcess),
                    "promote launch must publish");
            check(controller.attach(promoted.token, new FakeBinder(),
                    candidate -> candidate == promoteProcess).accepted,
                    "promote service must attach");

            FakeConnection daemonRebind = new FakeConnection();
            check(controller.reserve(promoteKey, "rebind-daemon", 1, true, false,
                            daemonRebind).kind == UserServiceController.ReservationKind.ALIVE,
                    "same-version daemon rebind must reuse the alive service");
            check(!controller.connectionDied(promoted.token, initialNonDaemon),
                    "service promoted to daemon must survive first connection death");
            check(!controller.connectionDied(promoted.token, daemonRebind),
                    "service promoted to daemon must survive last connection death");
            check(controller.state(promoted.token) == UserServiceController.State.ALIVE,
                    "promoted daemon service must remain alive with zero connections");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void deadAliveBinderIsRetiredAndReplacedOrOmittedOnPeek() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add,
                            binder -> binder != null && binder.alive);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "ping.app", "PingService", "worker");

            FakeConnection firstConn = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> first =
                    controller.reserve(key, "ping-1", 1, true, false, firstConn);
            FakeProcess firstProcess = new FakeProcess();
            FakeBinder firstBinder = new FakeBinder();
            check(controller.launched(first.token, firstProcess), "first launch must publish");
            check(controller.attach(first.token, firstBinder,
                    candidate -> candidate == firstProcess).accepted,
                    "first binder must attach");

            // Simulate binder dying before linkToDeath callback runs.
            firstBinder.alive = false;

            FakeConnection secondConn = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> replacement =
                    controller.reserve(key, "ping-2", 1, true, false, secondConn);
            check(replacement.kind == UserServiceController.ReservationKind.CREATED,
                    "dead alive binder must be retired and replaced even at the same version");
            check("ping-2".equals(replacement.token), "replacement must reserve the new token");
            check(retired.size() == 1, "dead binder replacement must publish one cleanup");
            UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess> firstCleanup =
                    retired.get(0);
            check(firstCleanup.state == UserServiceController.State.STALE
                            && firstCleanup.reason
                                    == UserServiceController.RetirementReason.SERVICE_DIED
                            && firstCleanup.service == firstBinder
                            && firstCleanup.process == firstProcess
                            && firstCleanup.connections.size() == 1
                            && firstCleanup.connections.get(0) == firstConn,
                    "dead binder cleanup must snapshot old binder, process, and connections");

            FakeProcess secondProcess = new FakeProcess();
            FakeBinder secondBinder = new FakeBinder();
            check(controller.launched(replacement.token, secondProcess),
                    "replacement launch must publish");
            check(controller.attach(replacement.token, secondBinder,
                    candidate -> candidate == secondProcess).accepted,
                    "replacement binder must attach");

            // Now simulate death before a noCreate (peekUserService) call.
            secondBinder.alive = false;
            FakeConnection peekConn = new FakeConnection();
            UserServiceController.Reservation<FakeBinder, FakeConnection, FakeProcess> peek =
                    controller.reserve(key, null, 1, true, true, peekConn);
            check(peek.kind == UserServiceController.ReservationKind.NOT_FOUND
                            && peek.service == null && peek.version == -1,
                    "noCreate on a dead binder must retire the entry and report NOT_FOUND");
            check(controller.size() == 0 && retired.size() == 2,
                    "noCreate on a dead binder must remove and publish cleanup");
            check(retired.get(1).connections.size() == 1
                            && retired.get(1).connections.get(0) == secondConn,
                    "failed noCreate caller must not receive a spurious died callback");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static void removeAndDisconnectReportRecordExistence() {
        ScheduledThreadPoolExecutor scheduler = daemonScheduler();
        try {
            List<UserServiceController.Cleanup<FakeBinder, FakeConnection, FakeProcess>> retired =
                    new ArrayList<>();
            UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller =
                    new UserServiceController<>(
                            scheduler, 30, TimeUnit.SECONDS, retired::add);
            UserServiceController.Key key = UserServiceController.Key.of(
                    0, 12345, "exist.app", "ExistService", null);
            FakeConnection connection = new FakeConnection();

            check(!controller.remove(key), "remove on missing key must return false");
            check(!controller.disconnect(key, connection),
                    "disconnect on missing key must return false");

            controller.reserve(key, "exist-1", 1, true, false, connection);
            List<String> unlinked = new ArrayList<>();
            controller.trackDeathLink("exist-1", connection, () -> unlinked.add("original"));
            controller.trackDeathLink("exist-1", connection, () -> unlinked.add("duplicate"));
            check(controller.disconnect(key, connection),
                    "disconnect on existing key must return true");
            check(unlinked.equals(List.of("duplicate")), "disconnect must keep owner tracking");
            check(controller.disconnect(key, null),
                    "disconnect with null callback on existing key must return true");
            check(controller.remove(key),
                    "remove on existing key must return true");
            check(retired.size() == 1 && retired.get(0).connections.isEmpty(),
                    "disconnected callback must be absent from removal snapshot");
            controller.trackDeathLink("exist-1", connection, () -> unlinked.add("late"));
            check(unlinked.equals(List.of("duplicate", "original", "late")),
                    "retired service must release disconnected and late links");
            check(!controller.remove(key),
                    "remove after removal must return false");
            check(!controller.disconnect(key, connection),
                    "disconnect after removal must return false");
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static UserServiceController<FakeBinder, FakeConnection, FakeProcess> controller(
            ScheduledThreadPoolExecutor scheduler) {
        return new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, cleanup -> {});
    }

    private static ScheduledThreadPoolExecutor daemonScheduler() {
        return new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "user-service-controller-test");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
