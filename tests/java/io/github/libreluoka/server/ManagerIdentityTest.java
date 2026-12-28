package io.github.libreluoka.server;

public final class ManagerIdentityTest {
    private static final int MANAGER_UID = 10_321;
    private static final String DIGEST = "digest-a";

    public static void main(String[] args) {
        MutableResolver resolver = new MutableResolver(MANAGER_UID, DIGEST);
        ManagerIdentity identity = new ManagerIdentity();

        require(identity.refresh(resolver), "initial manager identity was not resolved");
        require(identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "current manager identity was rejected");

        resolver.uninstalled = true;
        require(!identity.isCurrent(MANAGER_UID, resolver),
                "uninstalled manager remained trusted");

        resolver.uninstalled = false;
        require(!identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "observed removal restored old trust after reinstall");
        require(identity.refresh(resolver), "new server could not trust reinstalled manager");
        resolver.uid = MANAGER_UID;
        resolver.digest = "digest-attacker";
        require(!identity.isCurrent(MANAGER_UID, "digest-attacker", resolver),
                "replacement signature became trusted");
        require(!identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "installed signature change was not detected with the original caller");

        resolver.digest = DIGEST;
        require(identity.refresh(resolver), "identity reset failed");
        resolver.uid = MANAGER_UID + 1;
        resolver.digest = DIGEST;
        require(!identity.isCurrent(MANAGER_UID + 1, DIGEST, resolver),
                "reinstalled manager inherited old trust");

        resolver.uid = MANAGER_UID;
        resolver.digest = DIGEST;
        resolver.firstInstallTime++;
        require(!identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "same UID and signature reinstall inherited trust");
        require(identity.refresh(resolver), "reinstall identity reset failed");
        require(identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "unchanged installation was rejected");
        resolver.fail = true;
        require(!identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "package manager failure did not fail closed");

        resolver.fail = false;
        require(identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "original identity did not recover after transient resolver failure");

        resolver.uninstalled = true;
        require(!identity.refresh(resolver), "refresh succeeded without an installed manager");
        resolver.uninstalled = false;
        require(!identity.isCurrent(MANAGER_UID, DIGEST, resolver),
                "failed refresh retained stale trust");

        resolver.firstInstallTime = 0;
        require(!identity.refresh(resolver), "missing installation marker was trusted");
    }

    private static final class MutableResolver implements ManagerIdentity.Resolver {
        int uid;
        String digest;
        boolean uninstalled;
        boolean fail;
        long firstInstallTime = 1_700_000_000_000L;

        MutableResolver(int uid, String digest) {
            this.uid = uid;
            this.digest = digest;
        }

        @Override
        public ManagerIdentity.Resolved resolve() throws Exception {
            if (fail) throw new Exception("resolver unavailable");
            if (uninstalled) return null;
            return new ManagerIdentity.Resolved(uid, digest, firstInstallTime);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
