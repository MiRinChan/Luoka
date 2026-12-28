package io.github.libreluoka.naruru;

import java.util.ArrayList;
import java.util.List;

public final class PermissionRequest {
    public static final long NO_RESOLUTION_ATTEMPT = 0;

    public enum ResolutionState {
        PROMPT,
        RESOLVING,
        ERROR,
        RESOLVED,
        CANCELED
    }

    public static final class ResolutionSnapshot {
        public final ResolutionState state;
        public final boolean allowed;
        public final boolean oneTime;
        public final String error;

        private ResolutionSnapshot(ResolutionState state, boolean allowed,
                boolean oneTime, String error) {
            this.state = state;
            this.allowed = allowed;
            this.oneTime = oneTime;
            this.error = error;
        }
    }

    public interface ResolutionListener {
        void onResolutionChanged();
    }

    public final int userId;
    public final int uid;
    public final int pid;
    public final int requestCode;
    public final int serverMode;
    public final String packageName;
    public final String signingDigest;
    public final String requestToken;
    public final int presentationId;
    public final String presentationNonce;
    private final long createdAtMillis;

    private ResolutionState resolutionState = ResolutionState.PROMPT;
    private long nextResolutionAttempt = 1;
    private long resolutionAttempt = NO_RESOLUTION_ATTEMPT;
    private boolean resolutionAllowed;
    private boolean resolutionOneTime;
    private String resolutionError = "";
    private Runnable serverLauncher;
    private final List<ResolutionListener> resolutionListeners = new ArrayList<>();

    PermissionRequest(int userId, int uid, int pid, int requestCode, int serverMode,
            String packageName, String signingDigest, String requestToken, int presentationId,
            String presentationNonce) {
        this(userId, uid, pid, requestCode, serverMode, packageName, signingDigest, requestToken,
                presentationId, presentationNonce, System.currentTimeMillis());
    }

    PermissionRequest(int userId, int uid, int pid, int requestCode, int serverMode,
            String packageName, String signingDigest, String requestToken, int presentationId,
            String presentationNonce, long createdAtMillis) {
        this.userId = userId;
        this.uid = uid;
        this.pid = pid;
        this.requestCode = requestCode;
        this.serverMode = serverMode;
        this.packageName = packageName;
        this.signingDigest = signingDigest;
        this.requestToken = requestToken;
        this.presentationId = presentationId;
        this.presentationNonce = presentationNonce;
        this.createdAtMillis = createdAtMillis;
    }

    long createdAtMillis() {
        return createdAtMillis;
    }

    synchronized void setServerLauncher(Runnable launcher) {
        serverLauncher = launcher;
    }

    // Older servers rely on the manager to show the next dialog itself.
    boolean launchFromServer() {
        Runnable launch;
        synchronized (this) {
            if (resolutionState != ResolutionState.PROMPT) return true;
            launch = serverLauncher;
        }
        if (launch == null) return false;
        launch.run();
        return true;
    }

    String identityKey() {
        return userId + ":" + uid + ":" + pid + ":" + requestCode + ":" + serverMode
                + ":" + requestToken;
    }

    public long tryBeginResolution(boolean allowed, boolean oneTime) {
        long attempt;
        synchronized (this) {
            if (resolutionState == ResolutionState.RESOLVING
                    || resolutionState == ResolutionState.RESOLVED
                    || resolutionState == ResolutionState.CANCELED) {
                return NO_RESOLUTION_ATTEMPT;
            }
            resolutionState = ResolutionState.RESOLVING;
            resolutionAllowed = allowed;
            resolutionOneTime = oneTime;
            resolutionError = "";
            resolutionAttempt = nextResolutionAttempt++;
            attempt = resolutionAttempt;
        }
        notifyResolutionChanged();
        return attempt;
    }

    public long retryResolution() {
        long attempt;
        synchronized (this) {
            if (resolutionState != ResolutionState.ERROR) {
                return NO_RESOLUTION_ATTEMPT;
            }
            resolutionState = ResolutionState.RESOLVING;
            resolutionError = "";
            resolutionAttempt = nextResolutionAttempt++;
            attempt = resolutionAttempt;
        }
        notifyResolutionChanged();
        return attempt;
    }

    public boolean failResolution(long attempt, String error) {
        synchronized (this) {
            if (!isCurrentResolution(attempt)) return false;
            resolutionState = ResolutionState.ERROR;
            resolutionError = error != null ? error : "";
        }
        notifyResolutionChanged();
        return true;
    }

    public void cancel() {
        synchronized (this) {
            if (resolutionState == ResolutionState.RESOLVED) return;
            resolutionState = ResolutionState.CANCELED;
        }
        notifyResolutionChanged();
    }

    public boolean completeResolution(long attempt) {
        synchronized (this) {
            if (!isCurrentResolution(attempt)) return false;
            resolutionState = ResolutionState.RESOLVED;
            resolutionError = "";
        }
        notifyResolutionChanged();
        return true;
    }

    public synchronized ResolutionSnapshot resolutionSnapshot() {
        return new ResolutionSnapshot(resolutionState, resolutionAllowed,
                resolutionOneTime, resolutionError);
    }

    private boolean isCurrentResolution(long attempt) {
        return resolutionState == ResolutionState.RESOLVING
                && attempt != NO_RESOLUTION_ATTEMPT
                && attempt == resolutionAttempt;
    }

    public void addResolutionListener(ResolutionListener listener) {
        if (listener == null) return;
        synchronized (this) {
            if (!resolutionListeners.contains(listener)) {
                resolutionListeners.add(listener);
            }
        }
        listener.onResolutionChanged();
    }

    public synchronized void removeResolutionListener(ResolutionListener listener) {
        resolutionListeners.remove(listener);
    }

    private void notifyResolutionChanged() {
        List<ResolutionListener> listeners;
        synchronized (this) {
            listeners = new ArrayList<>(resolutionListeners);
        }
        for (ResolutionListener listener : listeners) {
            listener.onResolutionChanged();
        }
    }
}
