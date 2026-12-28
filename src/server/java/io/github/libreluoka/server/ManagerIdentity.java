package io.github.libreluoka.server;

final class ManagerIdentity {
    interface Resolver {
        Resolved resolve() throws Exception;
    }

    static final class Resolved {
        final int uid;
        final String signingDigest;
        final long firstInstallTime;

        Resolved(int uid, String signingDigest, long firstInstallTime) {
            this.uid = uid;
            this.signingDigest = signingDigest;
            this.firstInstallTime = firstInstallTime;
        }
    }

    private int trustedUid = -1;
    private String trustedSigningDigest = "";
    private long trustedFirstInstallTime;

    synchronized boolean refresh(Resolver resolver) {
        clear();
        try {
            Resolved resolved = resolver.resolve();
            if (!isUsable(resolved)) return false;
            trustedUid = resolved.uid;
            trustedSigningDigest = resolved.signingDigest;
            trustedFirstInstallTime = resolved.firstInstallTime;
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    synchronized boolean isCurrent(int callingUid, String callingSigningDigest,
            Resolver resolver) {
        if (!trustedSigningDigest.equals(callingSigningDigest)) return false;
        return isCurrent(callingUid, resolver);
    }

    synchronized boolean isCurrent(int callingUid, Resolver resolver) {
        if (callingUid != trustedUid || trustedSigningDigest.isEmpty()) {
            return false;
        }
        try {
            Resolved current = resolver.resolve();
            boolean matches = isUsable(current)
                    && current.uid == trustedUid
                    && trustedSigningDigest.equals(current.signingDigest)
                    && current.firstInstallTime == trustedFirstInstallTime;
            if (!matches) clear();
            return matches;
        } catch (Exception ignored) {
            return false;
        }
    }

    synchronized int trustedUid() {
        return trustedUid;
    }

    synchronized void clear() {
        trustedUid = -1;
        trustedSigningDigest = "";
        trustedFirstInstallTime = 0;
    }

    private static boolean isUsable(Resolved resolved) {
        return resolved != null && resolved.uid > 0
                && resolved.signingDigest != null && !resolved.signingDigest.isEmpty()
                && resolved.firstInstallTime > 0;
    }
}
