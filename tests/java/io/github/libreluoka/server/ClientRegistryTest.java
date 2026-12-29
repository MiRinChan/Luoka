package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ClientRegistryTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeDeathLinker implements ClientRegistry.DeathLinker<Object> {
        final Map<Object, Runnable> listeners = new HashMap<>();
        final AtomicInteger linkCalls = new AtomicInteger();
        final AtomicInteger unlinkCalls = new AtomicInteger();
        boolean failNextLink;
        boolean dieDuringLink;
        Runnable onLinkHook;

        @Override
        public Object linkToDeath(Object callback, Runnable onDeath) throws Exception {
            linkCalls.incrementAndGet();
            if (onLinkHook != null) onLinkHook.run();
            if (failNextLink) {
                failNextLink = false;
                throw new IllegalStateException("dead binder");
            }
            listeners.put(callback, onDeath);
            if (dieDuringLink) {
                dieDuringLink = false;
                onDeath.run();
            }
            return onDeath;
        }

        @Override
        public void unlinkToDeath(Object callback, Object token) {
            unlinkCalls.incrementAndGet();
            listeners.remove(callback, token);
        }

        void triggerDeath(Object callback) {
            Runnable listener = listeners.remove(callback);
            if (listener != null) listener.run();
        }
    }

    public static void main(String[] args) throws Exception {
        OwnedChildController children = new OwnedChildController();
        FakeDeathLinker linker = new FakeDeathLinker();
        PendingPermissionRequestStore.Limiter limiter =
                new PendingPermissionRequestStore.Limiter(16);
        List<String> retiredHooks = new ArrayList<>();
        ClientRegistry<Object> registry = new ClientRegistry<>(
                children,
                linker,
                4,
                () -> TimeUnit.SECONDS.toNanos(60),
                System::nanoTime,
                limiter,
                (uid, pid) -> retiredHooks.add(uid + ":" + pid),
                null);

        // linkToDeath must run before record is visible in registry.
        Object callback1 = new Object();
        AtomicBoolean visibleDuringLink = new AtomicBoolean(true);
        linker.onLinkHook = () -> visibleDuringLink.set(registry.findExact(10200, 500) != null);
        ClientRegistry.Registration<Object> first = registry.register(
                10200, 500, 0, "com.example.app", "sha256:abc", 13, callback1);
        linker.onLinkHook = null;
        require(!visibleDuringLink.get(), "record must not be published before linkToDeath");
        require(first.created, "first registration must report created=true");
        require(registry.findExact(10200, 500) == first.record, "registered client must be found");

        // Identical re-attach is idempotent and does not call linkToDeath again.
        int linksBefore = linker.linkCalls.get();
        ClientRegistry.Registration<Object> duplicate = registry.register(
                10200, 500, 0, "com.example.app", "sha256:abc", 13, callback1);
        require(!duplicate.created, "identical re-attach must report created=false");
        require(duplicate.record == first.record, "identical re-attach must reuse record");
        require(linker.linkCalls.get() == linksBefore,
                "identical re-attach must not call linkToDeath again");

        // Conflicting re-attach on any identity field or callback must throw SecurityException.
        Object[][] conflicts = {
            {1, "com.example.app", "sha256:abc", 13, callback1},
            {0, "com.example.other", "sha256:abc", 13, callback1},
            {0, "com.example.app", "sha256:def", 13, callback1},
            {0, "com.example.app", "sha256:abc", 12, callback1},
            {0, "com.example.app", "sha256:abc", 13, new Object()},
        };
        for (Object[] conflict : conflicts) {
            boolean rejected = false;
            try {
                registry.register(10200, 500, (Integer) conflict[0], (String) conflict[1],
                        (String) conflict[2], (Integer) conflict[3], conflict[4]);
            } catch (SecurityException expected) {
                rejected = true;
            }
            require(rejected, "conflicting re-attach must be rejected");
        }
        require(linker.linkCalls.get() == linksBefore,
                "conflicting re-attach must fail before linkToDeath");

        // Owner child processes and pending requests are cleaned up when client dies.
        AtomicBoolean childTerminated = new AtomicBoolean(false);
        require(children.register(first.record.processOwner,
                terminate -> childTerminated.set(terminate)), "child registration must succeed");
        PendingPermissionRequestStore.Entry visible =
                first.record.pendingRequests.offer(7, "tok").entry;
        PendingPermissionRequestStore.Entry inFlight =
                first.record.pendingRequests.offer(8, "in-flight").entry;
        AtomicInteger dismissals = new AtomicInteger();
        visible.onWithdrawal(dismissals::incrementAndGet);
        require(limiter.size() == 2, "both pending requests should hold permits");

        linker.triggerDeath(callback1);
        require(registry.findExact(10200, 500) == null, "dead client must be removed");
        require(childTerminated.get(), "owned child must be terminated on client death");
        require(limiter.size() == 0, "pending requests must be released on retirement");
        require(dismissals.get() == 1, "death must dismiss the visible prompt");
        inFlight.onWithdrawal(dismissals::incrementAndGet);
        require(dismissals.get() == 2, "a late manager reply must dismiss its prompt too");
        first.record.pendingRequests.retire();
        require(dismissals.get() == 2, "retirement must not repeat a dismissal");
        require(first.record.pendingRequests.offer(9, "late") == null && limiter.size() == 0,
                "a concurrent request cannot publish a prompt after client death");
        require(retiredHooks.contains("10200:500"), "retire hook must run on death");

        // linkToDeath failure must not leave a leaked record.
        linker.failNextLink = true;
        boolean linkFailed = false;
        try {
            registry.register(10201, 501, 0, "com.example.fail", "sha256:111", 13,
                    new Object());
        } catch (IllegalStateException expected) {
            linkFailed = true;
        }
        require(linkFailed, "linkToDeath failure must propagate");
        require(registry.findExact(10201, 501) == null,
                "failed linkToDeath must not publish record");

        // Death firing synchronously during linkToDeath must reject attach cleanly.
        linker.dieDuringLink = true;
        boolean diedDuringAttach = false;
        try {
            registry.register(10202, 502, 0, "com.example.race", "sha256:222", 13,
                    new Object());
        } catch (ClientRegistry.RetiringException expected) {
            diedDuringAttach = true;
        }
        require(diedDuringAttach, "death during linkToDeath must throw RetiringException");
        require(registry.findExact(10202, 502) == null,
                "record dead during attach must not remain published");

        // Two-thread race: client dies on another thread (binder death thread) while
        // register() still holds synchronized(record) inside linkToDeath. The retired
        // record must NEVER stay published in the registry.
        Object callbackRace = new Object();
        java.util.concurrent.CountDownLatch deathStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Thread> deathThreadRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        linker.onLinkHook = () -> {};
        ClientRegistry.DeathLinker<Object> raceLinker = new ClientRegistry.DeathLinker<Object>() {
            @Override
            public Object linkToDeath(Object callback, Runnable onDeath) throws Exception {
                if (callback == callbackRace) {
                    Thread deathThread = new Thread(() -> {
                        deathStarted.countDown();
                        onDeath.run();
                    }, "test-binder-death");
                    deathThreadRef.set(deathThread);
                    deathThread.start();
                    deathStarted.await(5, TimeUnit.SECONDS);
                    // Wait until the death thread is queued behind synchronized(record) or finished.
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (deathThread.getState() == Thread.State.RUNNABLE
                            && System.nanoTime() < deadline) {
                        Thread.onSpinWait();
                    }
                }
                return onDeath;
            }

            @Override
            public void unlinkToDeath(Object callback, Object token) {}
        };
        ClientRegistry<Object> raceRegistry = new ClientRegistry<>(
                children, raceLinker, 4, () -> TimeUnit.SECONDS.toNanos(60),
                System::nanoTime, limiter, null, null);
        try {
            raceRegistry.register(10299, 599, 0, "com.example.race2", "sha256:999", 13,
                    callbackRace);
        } catch (ClientRegistry.RetiringException ignored) {
            // Either retiring during attach or cleaned up immediately after release is valid.
        }
        Thread deathThread = deathThreadRef.get();
        require(deathThread != null, "death thread must have been spawned");
        deathThread.join(5000);
        require(!deathThread.isAlive(), "death thread must finish");
        require(raceRegistry.findExact(10299, 599) == null,
                "concurrent death during linkToDeath must not leave a retired record published");
        // Subsequent attach for the same reused uid:pid must succeed cleanly.
        Object callbackReused = new Object();
        ClientRegistry.Registration<Object> reused = raceRegistry.register(
                10299, 599, 0, "com.example.race2", "sha256:999", 13, callbackReused);
        require(reused.created && raceRegistry.findExact(10299, 599) == reused.record,
                "re-attach after concurrent death race must succeed");

        // Explicit retire with unlinkDeath=true unlinks recipient.
        Object callback3 = new Object();
        ClientRegistry.Registration<Object> third = registry.register(
                10203, 503, 0, "com.example.unlink", "sha256:333", 13, callback3);
        int unlinksBefore = linker.unlinkCalls.get();
        registry.retire(third.record, true);
        require(linker.unlinkCalls.get() == unlinksBefore + 1,
                "retire(unlinkDeath=true) must unlink death recipient");
        require(registry.findExact(10203, 503) == null, "retired record must be removed");

        System.out.println("ClientRegistryTest passed");
    }
}
