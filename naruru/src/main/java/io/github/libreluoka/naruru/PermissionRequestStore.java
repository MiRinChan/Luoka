package io.github.libreluoka.naruru;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

public final class PermissionRequestStore {
    private static final long REQUEST_TTL_MILLIS = 5 * 60 * 1000;
    private final LinkedHashMap<String, PermissionRequest> requests = new LinkedHashMap<>();
    private final java.util.function.LongSupplier clock;
    private final AtomicInteger nextPresentationId = new AtomicInteger(1);

    public PermissionRequestStore() {
        this(System::currentTimeMillis);
    }

    PermissionRequestStore(java.util.function.LongSupplier clock) {
        this.clock = clock;
    }

    public synchronized PermissionRequest enqueue(int userId, int uid, int pid, int requestCode,
            int serverMode, String packageName, String signingDigest, String requestToken) {
        purgeExpired();
        String pkg = packageName != null ? packageName : "";
        String digest = signingDigest != null ? signingDigest : "";
        String token = requireRequestToken(requestToken);
        String key = identityKey(userId, uid, pid, requestCode, serverMode, token);
        PermissionRequest existing = requests.get(key);
        if (existing != null) {
            if (!existing.packageName.equals(pkg) || !existing.signingDigest.equals(digest)) {
                throw new IllegalArgumentException("duplicate request identity changed payload");
            }
            return existing;
        }
        PermissionRequest request = new PermissionRequest(userId, uid, pid, requestCode,
                serverMode, pkg, digest, token, nextPresentationId.getAndIncrement(),
                UUID.randomUUID().toString(), clock.getAsLong());
        requests.put(request.identityKey(), request);
        return request;
    }

    public synchronized PermissionRequest restore(int userId, int uid, int pid, int requestCode,
            int serverMode, String packageName, String signingDigest,
            String requestToken, int presentationId, String presentationNonce) {
        purgeExpired();
        if (presentationId <= 0 || presentationId == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("invalid presentation id");
        }
        if (presentationNonce == null || presentationNonce.isEmpty()) {
            throw new IllegalArgumentException("missing presentation nonce");
        }

        String pkg = packageName != null ? packageName : "";
        String digest = signingDigest != null ? signingDigest : "";
        String token = requireRequestToken(requestToken);
        String key = identityKey(userId, uid, pid, requestCode, serverMode, token);
        PermissionRequest existing = requests.get(key);
        if (existing != null) {
            if (!existing.packageName.equals(pkg)
                    || !existing.signingDigest.equals(digest)
                    || existing.presentationId != presentationId
                    || !existing.presentationNonce.equals(presentationNonce)) {
                throw new IllegalArgumentException("restored request payload changed");
            }
            return existing;
        }
        // A delayed launch must not restore a withdrawn dialog in this process.
        if (presentationId < nextPresentationId.get()) {
            throw new IllegalArgumentException("retired presentation id");
        }
        for (PermissionRequest request : requests.values()) {
            if (request.presentationId == presentationId
                    || request.presentationNonce.equals(presentationNonce)) {
                throw new IllegalArgumentException("presentation identity already used");
            }
        }

        PermissionRequest request = new PermissionRequest(userId, uid, pid, requestCode,
                serverMode, pkg, digest, token, presentationId, presentationNonce, clock.getAsLong());
        requests.put(request.identityKey(), request);
        nextPresentationId.updateAndGet(current -> Math.max(current, presentationId + 1));
        return request;
    }

    public synchronized PermissionRequest peek() {
        purgeExpired();
        return requests.isEmpty() ? null : requests.values().iterator().next();
    }

    public synchronized PermissionRequest findPresentation(int id, String nonce) {
        purgeExpired();
        for (PermissionRequest request : requests.values()) {
            if (request.presentationId == id && request.presentationNonce.equals(nonce)) {
                return request;
            }
        }
        return null;
    }

    public synchronized boolean removePresentation(int id, String nonce) {
        PermissionRequest request = findPresentation(id, nonce);
        return request != null && requests.remove(request.identityKey()) != null;
    }

    public synchronized PermissionRequest removePresentationAndPeek(int id, String nonce) {
        PermissionRequest request = findPresentation(id, nonce);
        if (request == null || requests.remove(request.identityKey()) == null) return null;
        return peek();
    }

    PermissionRequest withdraw(PermissionRequest request) {
        PermissionRequest next = null;
        synchronized (this) {
            boolean oldest = !requests.isEmpty() && requests.values().iterator().next() == request;
            if (requests.remove(request.identityKey(), request) && oldest) next = peek();
        }
        request.cancel();
        return next;
    }

    public synchronized List<PermissionRequest> snapshot() {
        return new ArrayList<>(requests.values());
    }

    public synchronized List<PermissionRequest> removeAll() {
        List<PermissionRequest> removed = new ArrayList<>(requests.values());
        requests.clear();
        return removed;
    }

    public synchronized int size() { return requests.size(); }

    private static String identityKey(int userId, int uid, int pid, int requestCode,
            int serverMode, String requestToken) {
        return userId + ":" + uid + ":" + pid + ":" + requestCode + ":" + serverMode
                + ":" + requestToken;
    }
    private void purgeExpired() {
        long cutoff = clock.getAsLong() - REQUEST_TTL_MILLIS;
        requests.values().removeIf(request -> request.createdAtMillis() < cutoff);
    }


    private static String requireRequestToken(String requestToken) {
        if (requestToken == null || requestToken.isEmpty()) {
            throw new IllegalArgumentException("missing request token");
        }
        return requestToken;
    }
}
