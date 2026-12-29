package io.github.libreluoka.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ClientAccessPolicyTest {
    private static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final int MANAGER_UID = 10100;
    private static final String MANAGER_DIGEST = "sha256:mgr";
    private static final int CLIENT_UID = 10200;
    private static final int USER_0 = 0;

    public static void main(String[] args) throws Exception {
        testTrustedManagerAllowedWithoutGrantAndClearedOnIdentityChange();
        testMultiProcessClientsWithSameUidHaveIndependentLifecycles();
        testUninstallSignatureChangeAndUidReuseFailClosed();
        System.out.println("ClientAccessPolicyTest passed");
    }

    private static void testTrustedManagerAllowedWithoutGrantAndClearedOnIdentityChange()
            throws Exception {
        TestHarness harness = new TestHarness();
        try {
            harness.managerResolver.uid = MANAGER_UID;
            harness.managerResolver.digest = MANAGER_DIGEST;
            harness.managerResolver.firstInstallTime = 1_700_000_000_000L;
            require(harness.managerIdentity.refresh(harness.managerResolver),
                    "manager refresh failed");

            // Manager has no entry in GrantStore yet.
            ClientAccessPolicy.AttachDecision attach = harness.policy.evaluateAttach(
                    USER_0, MANAGER_UID, MANAGER_PACKAGE, MANAGER_DIGEST);
            require(attach.trustedManager && attach.permissionGranted,
                    "trusted manager was not allowed without grant");

            ClientRegistry.Registration<FakeCallback> reg = harness.clients.register(
                    MANAGER_UID, 501, USER_0, MANAGER_PACKAGE, MANAGER_DIGEST, 13,
                    new FakeCallback());
            require(harness.policy.requireAllowedClient(MANAGER_UID, 501) == reg.record,
                    "trusted manager failed requireAllowedClient");

            // Signing certificate changed -> fail closed and clear ManagerIdentity.
            harness.managerResolver.digest = "sha256:mgr-attacker";
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(MANAGER_UID, 501),
                    "manager with changed signing digest remained allowed");
            require(harness.managerIdentity.trustedUid() == -1,
                    "ManagerIdentity was not cleared on signature change");

            // Restore digest, refresh, then change firstInstallTime (reinstall at same UID/key).
            harness.managerResolver.digest = MANAGER_DIGEST;
            require(harness.managerIdentity.refresh(harness.managerResolver),
                    "manager re-refresh failed");
            require(harness.policy.requireAllowedClient(MANAGER_UID, 501) == reg.record,
                    "refreshed manager was rejected");
            harness.managerResolver.firstInstallTime++;
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(MANAGER_UID, 501),
                    "manager with changed firstInstallTime remained allowed");
            require(harness.managerIdentity.trustedUid() == -1,
                    "ManagerIdentity was not cleared on firstInstallTime change");
        } finally {
            harness.close();
        }
    }

    private static void testMultiProcessClientsWithSameUidHaveIndependentLifecycles()
            throws Exception {
        TestHarness harness = new TestHarness();
        try {
            GrantRecord durable = new GrantRecord(USER_0, CLIENT_UID, "com.example.multi",
                    "sha256:multi", GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
            harness.durableGrants.replaceForUidMode(
                    USER_0, CLIENT_UID, GrantRecord.MODE_SHELL, Collections.singletonList(durable));

            FakeCallback cb1 = new FakeCallback();
            FakeCallback cb2 = new FakeCallback();
            ClientRegistry.Registration<FakeCallback> p1 = harness.clients.register(
                    CLIENT_UID, 1001, USER_0, "com.example.multi", "sha256:multi", 13, cb1);
            ClientRegistry.Registration<FakeCallback> p2 = harness.clients.register(
                    CLIENT_UID, 1002, USER_0, "com.example.multi", "sha256:multi", 13, cb2);

            require(harness.policy.requireAllowedClient(CLIENT_UID, 1001) == p1.record,
                    "process 1 was rejected");
            require(harness.policy.requireAllowedClient(CLIENT_UID, 1002) == p2.record,
                    "process 2 was rejected");

            // Process 1 dies; process 2 must remain attached and allowed.
            cb1.die();
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(CLIENT_UID, 1001),
                    "dead process 1 remained allowed");
            require(harness.policy.requireAllowedClient(CLIENT_UID, 1002) == p2.record,
                    "process 2 was affected by process 1 retirement");

            // Also verify per-process session grants remain isolated across same-UID processes.
            harness.durableGrants.removePackage(USER_0, CLIENT_UID, "com.example.multi");
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(CLIENT_UID, 1002),
                    "process 2 retained access after durable grant removal");
            p2.record.grantState.allowForSession();
            ClientRegistry.Registration<FakeCallback> p3 = harness.clients.register(
                    CLIENT_UID, 1003, USER_0, "com.example.multi", "sha256:multi", 13,
                    new FakeCallback());
            require(harness.policy.requireAllowedClient(CLIENT_UID, 1002) == p2.record,
                    "process 2 session grant failed");
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(CLIENT_UID, 1003),
                    "process 3 inherited process 2 session grant");
            harness.clients.retire(p3.record, true);
        } finally {
            harness.close();
        }
    }

    private static void testUninstallSignatureChangeAndUidReuseFailClosed() throws Exception {
        TestHarness harness = new TestHarness();
        try {
            String origPkg = "com.example.target";
            String origDigest = "sha256:orig";
            harness.packageSource.uidPackages.put(CLIENT_UID, Collections.singletonList(origPkg));
            harness.packageSource.packageUids.put(USER_0 + ":" + origPkg, CLIENT_UID);
            harness.packageSource.digests.put(USER_0 + ":" + origPkg, origDigest);

            GrantRecord durable = new GrantRecord(USER_0, CLIENT_UID, origPkg, origDigest,
                    GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
            harness.durableGrants.replaceForUidMode(
                    USER_0, CLIENT_UID, GrantRecord.MODE_SHELL, Collections.singletonList(durable));

            ClientRegistry.Registration<FakeCallback> reg = harness.clients.register(
                    CLIENT_UID, 2001, USER_0, origPkg, origDigest, 13, new FakeCallback());
            reg.record.grantState.allowForSession();
            AtomicInteger forceStopped = new AtomicInteger();

            // 1. In-place upgrade with signature change: old session cleared, new attach fails closed.
            String newDigest = "sha256:resigned";
            harness.packageSource.digests.put(USER_0 + ":" + origPkg, newDigest);
            harness.policy.applyPackageChange(
                    ClientAccessPolicy.PackageChangeKind.REPLACED, origPkg, CLIENT_UID, true,
                    harness.identityResolver, (pkg, user) -> forceStopped.incrementAndGet());
            require(!reg.record.grantState.isSessionAllowed(),
                    "package replace did not clear session grant");
            ClientAccessPolicy.AttachDecision resignedAttach = harness.policy.evaluateAttach(
                    USER_0, CLIENT_UID, origPkg, newDigest);
            require(!resignedAttach.permissionGranted,
                    "resigned package inherited previous signature grant");

            // 2. Full uninstall + UID reuse by another app: grants purged and new app denied.
            ClientAccessPolicy.PackageChangeResult removal = harness.policy.applyPackageChange(
                    ClientAccessPolicy.PackageChangeKind.REMOVED, origPkg, CLIENT_UID, false,
                    harness.identityResolver, (pkg, user) -> forceStopped.incrementAndGet());
            require(removal.purgedGrants && forceStopped.get() == 1,
                    "uninstall did not purge grants and force-stop package");
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(CLIENT_UID, 2001),
                    "old record remained allowed after uninstall");
            require(harness.grantStore.checkAttachPermission(
                    USER_0, CLIENT_UID, origPkg, origDigest, GrantRecord.MODE_SHELL)
                            == GrantStore.DECISION_UNKNOWN_DENIED,
                    "durable grant remained in GrantStore after uninstall");

            // UID reused by a new package -> must fail closed on attach and requireAllowedClient.
            String reusedPkg = "com.example.reused";
            String reusedDigest = "sha256:reused";
            ClientAccessPolicy.AttachDecision reusedAttach = harness.policy.evaluateAttach(
                    USER_0, CLIENT_UID, reusedPkg, reusedDigest);
            require(!reusedAttach.permissionGranted,
                    "UID reuse inherited previous owner grant");
            harness.clients.register(
                    CLIENT_UID, 2002, USER_0, reusedPkg, reusedDigest, 13, new FakeCallback());
            expectSecurityException(
                    () -> harness.policy.requireAllowedClient(CLIENT_UID, 2002),
                    "reused UID process was allowed without explicit grant");
        } finally {
            harness.close();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectSecurityException(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (SecurityException expected) {
            // expected
        }
    }

    private static final class FakeCallback {
        volatile Runnable deathCallback;

        void die() {
            Runnable cb = deathCallback;
            if (cb != null) cb.run();
        }
    }

    private static final class FakePackageSource implements PackageIdentityResolver.PackageSource {
        final Map<Integer, List<String>> uidPackages = new HashMap<>();
        final Map<String, String> digests = new HashMap<>();
        final Map<String, Integer> packageUids = new HashMap<>();

        @Override
        public List<String> packagesForUid(int uid) {
            return uidPackages.getOrDefault(uid, Collections.emptyList());
        }

        @Override
        public String signingDigest(String packageName, int userId) {
            return digests.getOrDefault(userId + ":" + packageName, "");
        }

        @Override
        public int packageUid(String packageName, int userId) throws Exception {
            Integer uid = packageUids.get(userId + ":" + packageName);
            if (uid == null) throw new Exception("missing " + packageName);
            return uid;
        }
    }

    private static final class MutableManagerResolver implements ManagerIdentity.Resolver {
        int uid;
        String digest = "";
        long firstInstallTime;

        @Override
        public ManagerIdentity.Resolved resolve() {
            return new ManagerIdentity.Resolved(uid, digest, firstInstallTime);
        }
    }

    private static final class TestHarness {
        final Path tempDir;
        final OwnedChildController remoteProcesses = new OwnedChildController();
        final GrantStore grantStore = new GrantStore();
        final DurableGrantController durableGrants;
        final ScheduledExecutorService scheduler = new ScheduledThreadPoolExecutor(1);
        final UserServiceController<Object, Object, Object> userServices =
                new UserServiceController<>(scheduler, 30, TimeUnit.SECONDS, cleanup -> {});
        final ClientRegistry<FakeCallback> clients = new ClientRegistry<>(
                remoteProcesses,
                new ClientRegistry.DeathLinker<FakeCallback>() {
                    @Override
                    public Object linkToDeath(FakeCallback callback, Runnable onDeath) {
                        callback.deathCallback = onDeath;
                        return onDeath;
                    }

                    @Override
                    public void unlinkToDeath(FakeCallback callback, Object token) {
                        callback.deathCallback = null;
                    }
                },
                8,
                () -> TimeUnit.SECONDS.toNanos(10),
                System::nanoTime,
                new PendingPermissionRequestStore.Limiter(64),
                (u, p) -> {},
                msg -> {});
        final ManagerIdentity managerIdentity = new ManagerIdentity();
        final MutableManagerResolver managerResolver = new MutableManagerResolver();
        final FakePackageSource packageSource = new FakePackageSource();
        final PackageIdentityResolver identityResolver =
                new PackageIdentityResolver(packageSource, msg -> {});
        final ClientAccessPolicy<FakeCallback> policy;

        TestHarness() throws Exception {
            tempDir = Files.createTempDirectory("client-access-policy-test");
            GrantPersistence persistence = new GrantPersistence(tempDir.resolve("grants.txt").toFile());
            durableGrants = new DurableGrantController(persistence, grantStore);
            policy = new ClientAccessPolicy<>(
                    clients,
                    grantStore,
                    () -> durableGrants,
                    remoteProcesses,
                    userServices,
                    managerIdentity,
                    MANAGER_PACKAGE,
                    managerResolver,
                    () -> GrantRecord.MODE_SHELL,
                    (u, p) -> {},
                    msg -> {});
        }

        void close() throws Exception {
            userServices.shutdown();
            scheduler.shutdownNow();
            remoteProcesses.cleanupAll();
            Files.walk(tempDir)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
        }
    }
}
