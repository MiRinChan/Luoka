package io.github.libreluoka.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class DurableGrantControllerTest {
    public static void main(String[] args) throws Exception {
        testPersistenceFailureLeavesRuntimeUnchanged();
        testValidationRejectsInvalidRecordsBeforePersisting();
        testConcurrentReplacementsPublishOneMatchingSnapshot();
        System.out.println("all durable grant controller tests passed");
    }

    private static void testValidationRejectsInvalidRecordsBeforePersisting() throws Exception {
        Path path = Files.createTempDirectory("grant-controller-validate").resolve("grants.txt");
        GrantPersistence persistence = new GrantPersistence(path.toFile());
        GrantStore runtime = new GrantStore();
        DurableGrantController controller = new DurableGrantController(persistence, runtime);

        // Invalid server mode must fail before touching disk.
        boolean badModeRejected = false;
        try {
            controller.replaceExact(new GrantRecord(0, 10001, "app.bad", "sha256:abc", 99,
                    GrantRecord.FLAG_ALLOWED));
        } catch (IllegalArgumentException expected) {
            badModeRejected = true;
        }
        assertTrue(badModeRejected);
        assertTrue(!Files.exists(path));
        assertEquals(0, runtime.size());

        // One-time grant in replaceForUidMode must fail before touching disk.
        boolean oneTimeRejected = false;
        try {
            controller.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL,
                    List.of(record(10001, "app.once", GrantRecord.FLAG_ONE_TIME)));
        } catch (IllegalArgumentException expected) {
            oneTimeRejected = true;
        }
        assertTrue(oneTimeRejected);
        assertTrue(!Files.exists(path));
        assertEquals(0, runtime.size());
    }

    private static void testPersistenceFailureLeavesRuntimeUnchanged() throws Exception {
        Path path = Files.createTempDirectory("grant-controller").resolve("grants.txt");
        GrantPersistence persistence = new GrantPersistence(path.toFile(), (temporary, target) -> {
            throw new IOException("injected");
        });
        RecordingRuntime runtime = new RecordingRuntime();
        DurableGrantController controller = new DurableGrantController(persistence, runtime);

        try {
            controller.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL,
                    List.of(record(10001, "app.failed", GrantRecord.FLAG_ALLOWED)));
            throw new AssertionError("replacement unexpectedly succeeded");
        } catch (IOException expected) {
            assertEquals(0, runtime.replaceCount);
            assertEquals(0, persistence.snapshot().size());
        }
    }

    private static void testConcurrentReplacementsPublishOneMatchingSnapshot() throws Exception {
        Path path = Files.createTempDirectory("grant-controller").resolve("grants.txt");
        GrantPersistence persistence = new GrantPersistence(path.toFile());
        RecordingRuntime runtime = new RecordingRuntime();
        DurableGrantController controller = new DurableGrantController(persistence, runtime);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);

        Future<?> allow = workers.submit(() -> {
            replace(controller, start,
                    record(10001, "app.concurrent", GrantRecord.FLAG_ALLOWED));
            return null;
        });
        Future<?> deny = workers.submit(() -> {
            replace(controller, start,
                    record(10001, "app.concurrent", GrantRecord.FLAG_DENIED));
            return null;
        });
        start.countDown();
        allow.get();
        deny.get();
        workers.shutdown();

        List<GrantRecord> durable = persistence.snapshot();
        assertEquals(2, runtime.replaceCount);
        assertEquals(1, durable.size());
        assertTrue(durable.equals(runtime.records));
    }

    private static void replace(DurableGrantController controller, CountDownLatch start,
            GrantRecord record) throws Exception {
        start.await();
        controller.replaceForUidMode(record.userId, record.uid, record.serverMode,
                List.of(record));
    }

    private static GrantRecord record(int uid, String packageName, int flags) {
        return new GrantRecord(0, uid, packageName, "sha256:test",
                GrantRecord.MODE_SHELL, flags);
    }

    private static void assertEquals(int expected, int actual) {
        if (expected != actual) throw new AssertionError(expected + " != " + actual);
    }

    private static void assertTrue(boolean value) {
        if (!value) throw new AssertionError("expected true");
    }

    private static final class RecordingRuntime
            implements DurableGrantController.RuntimeSnapshot {
        int replaceCount;
        List<GrantRecord> records = List.of();

        @Override
        public void replaceForUidMode(int userId, int uid, int serverMode,
                List<GrantRecord> replacements) {
            replaceCount++;
            records = List.copyOf(replacements);
        }

        @Override
        public void updateExact(GrantRecord replacement) {
            java.util.ArrayList<GrantRecord> next = new java.util.ArrayList<>();
            for (GrantRecord record : records) {
                if (!record.key().equals(replacement.key())) next.add(record);
            }
            next.add(replacement);
            records = List.copyOf(next);
        }

        @Override
        public void removePackage(int userId, int uid, String packageName) {
            java.util.ArrayList<GrantRecord> kept = new java.util.ArrayList<>();
            for (GrantRecord record : records) {
                if (record.userId != userId || record.uid != uid
                        || !record.packageName.equals(packageName)) {
                    kept.add(record);
                }
            }
            records = List.copyOf(kept);
        }
    }
}
