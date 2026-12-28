package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class PendingPermissionRequestStore {
    interface Clock {
        long nanoTime();
    }

    static final class Entry {
        final int requestCode;
        final String token;
        final long createdAtNanos;
        private final CompletableFuture<Void> withdrawn = new CompletableFuture<>();
        private boolean presentationClaimed;

        Entry(int requestCode, String token, long createdAtNanos) {
            this.requestCode = requestCode;
            this.token = token;
            this.createdAtNanos = createdAtNanos;
        }

        // A requester can die while the manager is still preparing its reply.
        void onWithdrawal(Runnable dismiss) {
            withdrawn.thenRun(dismiss);
        }

        void withdraw() {
            withdrawn.complete(null);
        }

        boolean isWithdrawn() {
            return withdrawn.isDone();
        }
    }

    static final class OfferResult {
        final Entry entry;
        final boolean created;

        OfferResult(Entry entry, boolean created) {
            this.entry = entry;
            this.created = created;
        }
    }

    static final class DrainResult {
        final List<Entry> active;
        final List<Entry> expired;

        DrainResult(List<Entry> active, List<Entry> expired) {
            this.active = active;
            this.expired = expired;
        }
    }

    static final class Limiter {
        private final int capacity;
        private int count;

        Limiter(int capacity) {
            if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
            this.capacity = capacity;
        }

        synchronized boolean tryAcquire() {
            if (count >= capacity) return false;
            count++;
            return true;
        }

        synchronized void release() {
            if (count <= 0) throw new IllegalStateException("pending request permit underflow");
            count--;
        }

        synchronized int size() {
            return count;
        }
    }

    private final int capacity;
    private final long timeoutNanos;
    private final Clock clock;
    private final Limiter limiter;
    private final Map<Integer, Entry> entries = new LinkedHashMap<>();
    private boolean retired;

    PendingPermissionRequestStore(int capacity, long timeoutNanos, Clock clock) {
        this(capacity, timeoutNanos, clock, new Limiter(Integer.MAX_VALUE));
    }

    PendingPermissionRequestStore(
            int capacity, long timeoutNanos, Clock clock, Limiter limiter) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be positive");
        if (timeoutNanos < 1) throw new IllegalArgumentException("timeout must be positive");
        if (clock == null) throw new NullPointerException("clock");
        if (limiter == null) throw new NullPointerException("limiter");
        this.capacity = capacity;
        this.timeoutNanos = timeoutNanos;
        this.clock = clock;
        this.limiter = limiter;
    }

    OfferResult offer(int requestCode, String token) {
        if (token == null || token.isEmpty()) throw new IllegalArgumentException("empty token");
        Entry current;
        Entry created;
        synchronized (this) {
            if (retired) return null;
            long now = clock.nanoTime();
            current = entries.get(requestCode);
            if (current != null && !isExpired(current, now)) {
                return new OfferResult(current, false);
            }
            // Replacing an expired entry can reuse its existing permit.
            if (current == null && (entries.size() >= capacity || !limiter.tryAcquire())) {
                return null;
            }
            created = new Entry(requestCode, token, now);
            entries.put(requestCode, created);
        }
        if (current != null) current.withdraw();
        return new OfferResult(created, true);
    }

    // Presenting a dialog never consumes the user's pending decision.
    synchronized boolean claimPresentation(int requestCode, String token) {
        Entry current = entries.get(requestCode);
        if (current == null || !current.token.equals(token) || current.presentationClaimed
                || current.isWithdrawn() || isExpired(current, clock.nanoTime())) return false;
        current.presentationClaimed = true;
        return true;
    }

    synchronized Entry take(int requestCode) {
        Entry current = entries.get(requestCode);
        if (current == null || isExpired(current, clock.nanoTime())) {
            return null;
        }
        entries.remove(requestCode);
        limiter.release();
        return current;
    }

    synchronized Entry take(int requestCode, String token) {
        Entry current = entries.get(requestCode);
        if (current == null || token == null || !token.equals(current.token)) return null;
        if (isExpired(current, clock.nanoTime())) {
            return null;
        }
        entries.remove(requestCode);
        limiter.release();
        return current;
    }

    synchronized Entry takeExpired(int requestCode, String token) {
        Entry current = entries.get(requestCode);
        if (current == null || token == null || !token.equals(current.token)
                || !isExpired(current, clock.nanoTime())) {
            return null;
        }
        entries.remove(requestCode);
        limiter.release();
        return current;
    }

    synchronized Entry remove(int requestCode, String token) {
        Entry current = entries.get(requestCode);
        if (current == null || token == null || !token.equals(current.token)) return null;
        entries.remove(requestCode);
        limiter.release();
        return current;
    }

    synchronized List<Entry> takeAll() {
        List<Entry> result = new ArrayList<>(entries.values());
        entries.clear();
        for (int index = 0; index < result.size(); index++) limiter.release();
        return result;
    }

    void retire() {
        List<Entry> abandoned;
        synchronized (this) {
            retired = true;
            abandoned = takeAll();
        }
        for (Entry entry : abandoned) entry.withdraw();
    }

    synchronized DrainResult drainByAge() {
        long now = clock.nanoTime();
        List<Entry> active = new ArrayList<>();
        List<Entry> expired = new ArrayList<>();
        for (Entry entry : entries.values()) {
            (isExpired(entry, now) ? expired : active).add(entry);
        }
        int count = entries.size();
        entries.clear();
        for (int index = 0; index < count; index++) limiter.release();
        return new DrainResult(active, expired);
    }

    synchronized int size() {
        return entries.size();
    }

    private boolean isExpired(Entry entry, long now) {
        return now - entry.createdAtNanos >= timeoutNanos;
    }
}
