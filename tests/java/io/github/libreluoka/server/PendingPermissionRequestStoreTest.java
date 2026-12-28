package io.github.libreluoka.server;

import java.util.List;

public final class PendingPermissionRequestStoreTest {
    public static void main(String[] args) {
        FakeClock clock = new FakeClock();
        PendingPermissionRequestStore store =
                new PendingPermissionRequestStore(2, 100, clock);

        PendingPermissionRequestStore.OfferResult first = store.offer(1, "token-1");
        require(first != null && first.created, "first request was not created");
        PendingPermissionRequestStore.OfferResult duplicate = store.offer(1, "ignored");
        require(duplicate != null && !duplicate.created
                && duplicate.entry.token.equals("token-1"),
                "duplicate request code did not reuse the active token");
        require(store.offer(2, "token-2") != null, "second request was rejected");
        require(store.offer(3, "token-3") == null, "per-client limit was not enforced");

        require(!store.claimPresentation(1, "wrong"), "wrong token launched a dialog");
        require(store.claimPresentation(1, "token-1"), "first presentation failed");
        require(!store.claimPresentation(1, "token-1"), "duplicate launch was accepted");
        require(store.take(1, "wrong") == null, "wrong token consumed a request");
        require(store.take(1, "token-1") == first.entry,
                "matching token did not consume exactly once");
        require(store.take(1, "token-1") == null, "token was consumed twice");
        require(!first.entry.isWithdrawn(), "a normal decision must not cancel the dialog");

        clock.now = 99;
        require(store.takeExpired(2, "token-2") == null, "request expired too early");
        clock.now = 100;
        require(!store.claimPresentation(2, "token-2"), "expired dialog was launched");
        require(store.take(2, "token-2") == null,
                "expired manager result consumed a request");
        require(store.takeExpired(2, "token-2") != null, "request did not expire on time");

        PendingPermissionRequestStore.OfferResult old = store.offer(4, "old");
        require(old != null, "old request was not created");
        clock.now = 200;
        PendingPermissionRequestStore.OfferResult replacement = store.offer(4, "replacement");
        require(replacement != null && replacement.created
                && replacement.entry.token.equals("replacement"),
                "expired request code was not replaceable");
        require(old.entry.isWithdrawn() && !replacement.entry.isWithdrawn(),
                "reusing an expired code must withdraw only the old presentation");
        require(!store.claimPresentation(4, "old"), "old callback launched the replacement");
        require(store.claimPresentation(4, "replacement"), "fresh dialog was suppressed");

        store.offer(5, "token-5");
        List<PendingPermissionRequestStore.Entry> remaining = store.takeAll();
        require(!store.claimPresentation(5, "token-5"), "drained dialog was launched");
        require(remaining.size() == 2 && store.size() == 0,
                "takeAll did not atomically drain the store");

        PendingPermissionRequestStore.Limiter limiter =
                new PendingPermissionRequestStore.Limiter(2);
        PendingPermissionRequestStore firstClient =
                new PendingPermissionRequestStore(2, 100, clock, limiter);
        PendingPermissionRequestStore secondClient =
                new PendingPermissionRequestStore(2, 100, clock, limiter);
        require(firstClient.offer(10, "global-1") != null, "global first request failed");
        require(secondClient.offer(20, "global-2") != null, "global second request failed");
        require(firstClient.offer(11, "global-3") == null,
                "global request limit was not enforced across clients");
        require(limiter.size() == 2, "global limiter count is incorrect");
        firstClient.take(10);
        require(secondClient.offer(21, "global-after-release") != null,
                "consuming a request did not release its global permit");

        // Tokenless take(requestCode) must also reject expired entries.
        FakeClock expiryClock = new FakeClock();
        PendingPermissionRequestStore expiryStore =
                new PendingPermissionRequestStore(2, 50, expiryClock);
        expiryStore.offer(40, "tok-40");
        expiryClock.now = 50;
        require(expiryStore.take(40) == null,
                "tokenless take must not consume an expired request");
        require(expiryStore.takeExpired(40, "tok-40") != null,
                "expired request must remain eligible for takeExpired");

        FakeClock drainClock = new FakeClock();
        PendingPermissionRequestStore drainStore =
                new PendingPermissionRequestStore(3, 10, drainClock);
        drainStore.offer(30, "expired");
        drainClock.now = 9;
        drainStore.offer(31, "active");
        drainClock.now = 10;
        PendingPermissionRequestStore.DrainResult drained = drainStore.drainByAge();
        require(drained.expired.size() == 1 && drained.expired.get(0).requestCode == 30,
                "age drain did not separate the expired request");
        require(drained.active.size() == 1 && drained.active.get(0).requestCode == 31,
                "age drain did not preserve the active request");
    }

    private static final class FakeClock implements PendingPermissionRequestStore.Clock {
        long now;

        @Override
        public long nanoTime() {
            return now;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
