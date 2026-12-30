package io.github.libreluoka.server;

import java.util.Objects;

final class GrantRecord implements Comparable<GrantRecord> {
    static final int MODE_SHELL = 0;
    static final int MODE_ROOT = 1;
    static final int MODE_MODULE = 2;
    static final int FLAG_ALLOWED = 0;
    static final int FLAG_DENIED = 1;
    static final int FLAG_HIDDEN = 2;
    static final int FLAG_ONE_TIME = 3;

    final int userId;
    final int uid;
    final String packageName;
    final String signingDigest;
    final int serverMode;
    final int flags;
    // Zero preserves explicit manager decisions and pre-existing denials.
    final long retryAfterMillis;
    static final long DENIAL_COOLDOWN_MILLIS = 30L * 60 * 1000;

    GrantRecord(int userId, int uid, String packageName, String signingDigest,
            int serverMode, int flags) {
        this(userId, uid, packageName, signingDigest, serverMode, flags, 0);
    }

    GrantRecord(int userId, int uid, String packageName, String signingDigest,
            int serverMode, int flags, long retryAfterMillis) {
        if (retryAfterMillis < 0 || (retryAfterMillis != 0 && flags != FLAG_DENIED)) {
            throw new IllegalArgumentException("invalid permission retry time");
        }
        this.retryAfterMillis = retryAfterMillis;
        this.userId = userId;
        this.uid = uid;
        this.packageName = packageName != null ? packageName : "";
        this.signingDigest = signingDigest != null ? signingDigest : "";
        this.serverMode = serverMode;
        this.flags = flags;
    }

    boolean isDurable() {
        return flags != FLAG_ONE_TIME;
    }

    static String keyOf(int userId, int uid, String packageName, String signingDigest,
            int serverMode) {
        return userId + "\u0000" + uid + "\u0000"
                + (packageName != null ? packageName : "") + "\u0000"
                + (signingDigest != null ? signingDigest : "") + "\u0000"
                + serverMode;
    }

    String key() {
        return keyOf(userId, uid, packageName, signingDigest, serverMode);
    }

    @Override
    public int compareTo(GrantRecord other) {
        int order = key().compareTo(other.key());
        if (order == 0) order = Integer.compare(flags, other.flags);
        return order != 0 ? order : Long.compare(retryAfterMillis, other.retryAfterMillis);
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) return true;
        if (!(object instanceof GrantRecord)) return false;
        GrantRecord other = (GrantRecord) object;
        return userId == other.userId && uid == other.uid && serverMode == other.serverMode
                && retryAfterMillis == other.retryAfterMillis
                && flags == other.flags && packageName.equals(other.packageName)
                && signingDigest.equals(other.signingDigest);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, uid, packageName, signingDigest, serverMode, flags, retryAfterMillis);
    }
}
