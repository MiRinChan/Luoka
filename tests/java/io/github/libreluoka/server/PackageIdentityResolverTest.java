package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class PackageIdentityResolverTest {
    private static final int USER_0 = 0;
    private static final int UID_A = 10123;
    private static final int UID_B = 10124;

    public static void main(String[] args) throws Exception {
        testRejectsUnownedPackageAndMissingDigest();
        testSharedUidResolutionOrderPrefersLiveClientsThenPackageSource();
        testRejectsEmptyDigestInLiveOrFallbackRecord();
        testIsCurrentGrantIdentityRejectsReusedUidOrChangedSignature();
        testCheckDecisionForUidUsesLiveClientBeforePackageFallback();
        System.out.println("PackageIdentityResolverTest passed");
    }

    private static void testRejectsUnownedPackageAndMissingDigest() {
        FakePackageSource source = new FakePackageSource();
        source.uidPackages.put(UID_A, Arrays.asList("com.example.alpha"));
        source.digests.put(key("com.example.alpha", USER_0), "sha256:alpha");
        source.digests.put(key("com.example.empty", USER_0), "");
        source.uidPackages.put(UID_B, Arrays.asList("com.example.empty"));
        PackageIdentityResolver resolver = new PackageIdentityResolver(source, msg -> {});

        expectSecurityException(
                () -> resolver.verifyPackageBelongsToUid("com.example.other", UID_A),
                "package outside uid was accepted");
        expectSecurityException(
                () -> resolver.verifyPackageBelongsToUid("", UID_A),
                "empty package name was accepted");
        expectSecurityException(
                () -> resolver.resolveVerifiedSigningDigest("com.example.empty", UID_B, USER_0),
                "empty signing digest was accepted");
        expectSecurityException(
                () -> resolver.resolveVerifiedSigningDigest("com.example.missing", UID_A, USER_0),
                "missing package passed verified digest resolution");
        require("sha256:alpha".equals(
                resolver.resolveVerifiedSigningDigest("com.example.alpha", UID_A, USER_0)),
                "valid package digest mismatch");
    }

    private static void testSharedUidResolutionOrderPrefersLiveClientsThenPackageSource() {
        FakePackageSource source = new FakePackageSource();
        source.uidPackages.put(UID_A, Arrays.asList(
                "com.example.shared.one", "com.example.shared.two", "com.example.shared.three"));
        source.digests.put(key("com.example.shared.one", USER_0), "sha256:pm-one");
        source.digests.put(key("com.example.shared.two", USER_0), "sha256:pm-two");
        source.digests.put(key("com.example.shared.three", USER_0), "sha256:pm-three");

        PackageIdentityResolver resolver = new PackageIdentityResolver(source, msg -> {});

        // Live client attaches shared.two first; PM fallback appends shared.one and shared.three.
        List<ClientRegistry.ClientRecord<Object>> live = new ArrayList<>();
        live.add(new ClientRegistry.ClientRecord<>(UID_A, 2001, USER_0,
                "com.example.shared.two", "sha256:live-two", 13, new Object(), null, null));
        live.add(new ClientRegistry.ClientRecord<>(UID_B, 2002, USER_0,
                "com.example.other", "sha256:other", 13, new Object(), null, null));

        List<GrantRecord> resolved = resolver.resolveGrantRecordsForUid(
                USER_0, UID_A, GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED, live);
        require(resolved.size() == 3, "expected 3 shared-UID grant records");
        require("com.example.shared.two".equals(resolved.get(0).packageName)
                && "sha256:live-two".equals(resolved.get(0).signingDigest),
                "live client entry must come first with its verified digest");
        require("com.example.shared.one".equals(resolved.get(1).packageName)
                && "sha256:pm-one".equals(resolved.get(1).signingDigest),
                "first PM fallback package mismatch");
        require("com.example.shared.three".equals(resolved.get(2).packageName)
                && "sha256:pm-three".equals(resolved.get(2).signingDigest),
                "second PM fallback package mismatch");
    }

    private static void testRejectsEmptyDigestInLiveOrFallbackRecord() {
        FakePackageSource source = new FakePackageSource();
        source.uidPackages.put(UID_A, Arrays.asList("com.example.alpha", "com.example.nodigest"));
        source.digests.put(key("com.example.alpha", USER_0), "sha256:alpha");
        source.digests.put(key("com.example.nodigest", USER_0), "");
        PackageIdentityResolver resolver = new PackageIdentityResolver(source, msg -> {});

        expectSecurityException(
                () -> resolver.resolveGrantRecordsForUid(
                        USER_0, UID_A, GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED,
                        Collections.emptyList()),
                "missing PM digest should fail closed");

        source.uidPackages.put(UID_B, Collections.emptyList());
        List<ClientRegistry.ClientRecord<Object>> liveMissingDigest = Collections.singletonList(
                new ClientRegistry.ClientRecord<>(UID_B, 3001, USER_0,
                        "com.example.live.nodigest", "", 13, new Object(), null, null));
        expectSecurityException(
                () -> resolver.resolveGrantRecordsForUid(
                        USER_0, UID_B, GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED,
                        liveMissingDigest),
                "empty live digest should fail closed");
    }

    private static void testIsCurrentGrantIdentityRejectsReusedUidOrChangedSignature() {
        FakePackageSource source = new FakePackageSource();
        source.packageUids.put(key("com.example.original", USER_0), UID_A);
        source.digests.put(key("com.example.original", USER_0), "sha256:orig");
        PackageIdentityResolver resolver = new PackageIdentityResolver(source, msg -> {});

        GrantRecord valid = new GrantRecord(USER_0, UID_A, "com.example.original",
                "sha256:orig", GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
        require(resolver.isCurrentGrantIdentity(valid), "matching grant identity was rejected");

        // UID reused by another package after uninstall (original package removed or moved UID).
        source.packageUids.remove(key("com.example.original", USER_0));
        source.packageUids.put(key("com.example.reused", USER_0), UID_A);
        source.digests.put(key("com.example.reused", USER_0), "sha256:reused");
        require(!resolver.isCurrentGrantIdentity(valid),
                "uninstalled package grant remained valid after UID reuse");

        // Same package reinstalled at the same UID with a different signing certificate.
        source.packageUids.put(key("com.example.original", USER_0), UID_A);
        source.digests.put(key("com.example.original", USER_0), "sha256:resigned");
        require(!resolver.isCurrentGrantIdentity(valid),
                "resigned package grant remained valid");

        // Same package moved to a new UID.
        source.packageUids.put(key("com.example.original", USER_0), UID_B);
        source.digests.put(key("com.example.original", USER_0), "sha256:orig");
        require(!resolver.isCurrentGrantIdentity(valid),
                "package with changed UID remained valid");

        // PackageManager lookup throws -> fail closed.
        source.throwOnPackageUid = true;
        require(!resolver.isCurrentGrantIdentity(valid),
                "PackageManager failure did not fail closed");
    }

    private static void testCheckDecisionForUidUsesLiveClientBeforePackageFallback() {
        FakePackageSource source = new FakePackageSource();
        source.uidPackages.put(UID_A, Collections.singletonList("com.example.fallback"));
        source.digests.put(key("com.example.fallback", USER_0), "sha256:fb");
        PackageIdentityResolver resolver = new PackageIdentityResolver(source, msg -> {});

        GrantStore store = new GrantStore();
        store.loadAll(Arrays.asList(
                new GrantRecord(USER_0, UID_A, "com.example.live", "sha256:live",
                        GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED),
                new GrantRecord(USER_0, UID_A, "com.example.fallback", "sha256:fb",
                        GrantRecord.MODE_SHELL, GrantRecord.FLAG_DENIED)));

        List<ClientRegistry.ClientRecord<Object>> live = Collections.singletonList(
                new ClientRegistry.ClientRecord<>(UID_A, 4001, USER_0,
                        "com.example.live", "sha256:live", 13, new Object(), null, null));
        require(resolver.checkDecisionForUid(USER_0, UID_A, GrantRecord.MODE_SHELL, live, store)
                        == GrantStore.DECISION_ALLOWED,
                "live client decision should take precedence");
        require(resolver.checkDecisionForUid(USER_0, UID_A, GrantRecord.MODE_SHELL,
                        Collections.emptyList(), store) == GrantStore.DECISION_DENIED,
                "fallback PM decision should apply when no live client exists");
    }

    private static String key(String pkg, int userId) {
        return userId + ":" + pkg;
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

    private static final class FakePackageSource implements PackageIdentityResolver.PackageSource {
        final Map<Integer, List<String>> uidPackages = new HashMap<>();
        final Map<String, String> digests = new HashMap<>();
        final Map<String, Integer> packageUids = new HashMap<>();
        boolean throwOnPackageUid;

        @Override
        public List<String> packagesForUid(int uid) {
            return uidPackages.get(uid);
        }

        @Override
        public String signingDigest(String packageName, int userId) {
            return digests.getOrDefault(key(packageName, userId), "");
        }

        @Override
        public int packageUid(String packageName, int userId) throws Exception {
            if (throwOnPackageUid) throw new Exception("pm unavailable");
            Integer uid = packageUids.get(key(packageName, userId));
            if (uid == null) throw new Exception("package not found: " + packageName);
            return uid;
        }
    }
}
