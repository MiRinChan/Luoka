package io.github.libreluoka.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class GrantPersistenceTest {
    public static void main(String[] args) throws Exception {
        testThreeRecordLoadThenSingleUpdateKeepsThree();
        testOneTimeDiscarded();
        testPromptDenialCooldown();
        testMalformedRecordDiscardedWhileValidRecordsLoad();
        testDirectorySyncFailurePreservesRuntimeSnapshot();
        testDirectorySyncFailureRestoresTargetBytes();
        testFailedReplacePreservesBytes();
        testShellReplacementPreservesRootRecord();
        testPackageRemovalPreservesSharedUidSibling();
        testInsecureIdentityRecordsAreDiscarded();
        testReplacementRejectsIncompleteIdentity();
        testMalformedLoadDoesNotPublishPartialSnapshot();
        testPruneInvalidCommitsOnlyCurrentIdentities();
        testExactReplacementPreservesOtherSharedUidRecords();
        System.out.println("all Java grant persistence tests passed");
    }

    private static void testThreeRecordLoadThenSingleUpdateKeepsThree() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "allow 0 10001 app.one sha256:one\n"
                + "deny 0 10002 app.two sha256:two\n"
                + "hidden 0 10003 app.three sha256:three\n");
        GrantPersistence store = new GrantPersistence(path.toFile());
        assertEquals(3, store.load(GrantRecord.MODE_SHELL).records.size());
        store.replaceForUidMode(0, 10002, GrantRecord.MODE_SHELL, List.of(
                new GrantRecord(0, 10002, "app.two", "sha256:two",
                        GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED)));
        assertEquals(3, new GrantPersistence(path.toFile()).load(GrantRecord.MODE_SHELL).records.size());
    }

    private static void testPromptDenialCooldown() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        GrantPersistence disk = new GrantPersistence(path.toFile());
        long start = 1700000000000L;
        GrantRecord denial = new GrantRecord(0, 10001, "app.one", "digest", GrantRecord.MODE_SHELL,
                GrantRecord.FLAG_DENIED, start + GrantRecord.DENIAL_COOLDOWN_MILLIS);
        disk.replaceExact(denial);
        GrantRecord restored = new GrantPersistence(path.toFile()).load(GrantRecord.MODE_SHELL)
                .records.get(0);
        assertTrue(denial.equals(restored));
        GrantStore store = new GrantStore();
        store.updateExact(restored);
        long deadline = start + 1800000L;
        assertEquals(GrantStore.DECISION_DENIED, store.checkAttachPermission(
                0, 10001, "app.one", "digest", GrantRecord.MODE_SHELL, deadline - 1));
        assertEquals(GrantStore.DECISION_UNKNOWN_DENIED, store.checkAttachPermission(
                0, 10001, "app.one", "digest", GrantRecord.MODE_SHELL, deadline));
        store.updateExact(new GrantRecord(0, 10001, "app.one", "digest", GrantRecord.MODE_SHELL,
                GrantRecord.FLAG_DENIED));
        assertEquals(GrantStore.DECISION_DENIED, store.checkAttachPermission(
                0, 10001, "app.one", "digest", GrantRecord.MODE_SHELL, deadline + 1));
    }

    private static void testOneTimeDiscarded() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "onetime 0 10001 app.one sha256:one\n");
        GrantPersistence.LoadResult result = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL);
        assertEquals(0, result.records.size());
        assertEquals(1, result.discardedOneTimeRecords);
    }

    private static void testExactReplacementPreservesOtherSharedUidRecords() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        GrantPersistence store = new GrantPersistence(path.toFile());
        GrantRecord first = new GrantRecord(0, 10001, "app.one", "sha256:one",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
        GrantRecord sibling = new GrantRecord(0, 10001, "app.sibling", "sha256:sibling",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
        store.load(GrantRecord.MODE_SHELL);
        store.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL, List.of(first, sibling));
        store.replaceExact(new GrantRecord(0, 10001, "app.one", "sha256:one",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_DENIED));
        List<GrantRecord> records = store.snapshot();
        assertEquals(2, records.size());
        assertTrue(records.contains(sibling));
        assertTrue(records.contains(new GrantRecord(0, 10001, "app.one", "sha256:one",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_DENIED)));
    }

    private static void testMalformedRecordDiscardedWhileValidRecordsLoad() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "allow 0 10001 app.one sha256:one\nmalformed\n"
                + "v2 allow 0 10002 shell app.two sha256:two\n");
        GrantPersistence.LoadResult result = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL);
        assertEquals(2, result.records.size());
        assertEquals(1, result.discardedMalformedRecords);
    }

    private static void testDirectorySyncFailurePreservesRuntimeSnapshot() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        GrantPersistence store = new GrantPersistence(path.toFile(),
                (temporary, target) -> Files.move(temporary.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING),
                directory -> { throw new IOException("injected directory sync failure"); });
        try {
            store.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL, List.of(
                    new GrantRecord(0, 10001, "app.one", "sha256:one",
                            GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED)));
            throw new AssertionError("directory sync unexpectedly succeeded");
        } catch (IOException expected) {
            assertEquals(0, store.snapshot().size());
        }
    }

    private static void testFailedReplacePreservesBytes() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "allow 0 10001 app.one sha256:one\n");
        byte[] original = Files.readAllBytes(path);
        GrantPersistence store = new GrantPersistence(path.toFile(), (temporary, target) -> {
            throw new IOException("injected");
        });
        store.load(GrantRecord.MODE_SHELL);
        try {
            store.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL, List.of());
            throw new AssertionError("replace unexpectedly succeeded");
        } catch (IOException expected) {
            if (!java.util.Arrays.equals(original, Files.readAllBytes(path))) {
                throw new AssertionError("failed replacement changed target bytes");
            }
        }
    }

    private static void testDirectorySyncFailureRestoresTargetBytes() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "v2 allow 0 10001 shell app.one sha256:one\n");
        byte[] original = Files.readAllBytes(path);
        GrantPersistence store = new GrantPersistence(path.toFile(),
                (temporary, target) -> Files.move(temporary.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING),
                directory -> { throw new IOException("injected directory sync failure"); });
        store.load(GrantRecord.MODE_SHELL);
        try {
            store.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL, List.of());
            throw new AssertionError("directory sync unexpectedly succeeded");
        } catch (IOException expected) {
            if (!java.util.Arrays.equals(original, Files.readAllBytes(path))) {
                throw new AssertionError("directory sync failure changed target bytes");
            }
            assertEquals(1, store.snapshot().size());
        }
    }

    private static void testShellReplacementPreservesRootRecord() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "v2 allow 0 10001 shell app.one sha256:one\n"
                + "v2 deny 0 10001 root app.one sha256:one\n");
        GrantPersistence store = new GrantPersistence(path.toFile());
        store.load(GrantRecord.MODE_SHELL);
        store.replaceForUidMode(0, 10001, GrantRecord.MODE_SHELL, List.of(
                new GrantRecord(0, 10001, "app.one", "sha256:one",
                        GrantRecord.MODE_SHELL, GrantRecord.FLAG_HIDDEN)));
        List<GrantRecord> records = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL).records;
        assertEquals(2, records.size());
        assertTrue(records.stream().anyMatch(record -> record.serverMode == GrantRecord.MODE_ROOT
                && record.flags == GrantRecord.FLAG_DENIED));
    }

    private static void testPackageRemovalPreservesSharedUidSibling() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "v2 allow 0 10001 shell app.one sha256:one\n"
                + "v2 allow 0 10001 shell app.sibling sha256:sibling\n");
        GrantPersistence store = new GrantPersistence(path.toFile());
        store.load(GrantRecord.MODE_SHELL);
        store.removePackage(0, 10001, "app.one");
        List<GrantRecord> records = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL).records;
        assertEquals(1, records.size());
        assertTrue(records.get(0).packageName.equals("app.sibling"));
    }

    private static void testInsecureIdentityRecordsAreDiscarded() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "v2 allow 10 1010001 module _ _\n"
                + "v2 deny 10 1010002 module app.two _\n"
                + "v2 allow 10 1010003 module app.three sha256:three\n");
        GrantPersistence.LoadResult result = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL);
        assertEquals(1, result.records.size());
        assertEquals(2, result.discardedInsecureIdentityRecords);
    }

    private static void testReplacementRejectsIncompleteIdentity() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        GrantPersistence store = new GrantPersistence(path.toFile());
        try {
            store.replaceForUidMode(10, 1010001, GrantRecord.MODE_MODULE, List.of(
                    new GrantRecord(10, 1010001, "", "", GrantRecord.MODE_MODULE,
                            GrantRecord.FLAG_ALLOWED)));
            throw new AssertionError("incomplete identity unexpectedly persisted");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static void testMalformedLoadDoesNotPublishPartialSnapshot() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        GrantPersistence store = new GrantPersistence(path.toFile());
        Files.writeString(path, "allow 0 10001 app.one sha256:one\n");
        store.load(GrantRecord.MODE_SHELL);
        Files.writeString(path, "allow 0 10001 app.one sha256:one\nbroken\n");
        GrantPersistence.LoadResult result = store.load(GrantRecord.MODE_SHELL);
        assertEquals(1, result.records.size());
        assertEquals(1, result.discardedMalformedRecords);
        assertEquals(1, store.snapshot().size());
    }

    private static void testPruneInvalidCommitsOnlyCurrentIdentities() throws Exception {
        Path path = Files.createTempDirectory("grants").resolve("grants.txt");
        Files.writeString(path, "v2 allow 0 10001 shell app.current sha256:current\n"
                + "v2 deny 0 10002 shell app.reused sha256:old\n");
        GrantPersistence store = new GrantPersistence(path.toFile());
        store.load(GrantRecord.MODE_SHELL);
        List<GrantRecord> records = store.pruneInvalid(
                record -> record.packageName.equals("app.current"));
        assertEquals(1, records.size());
        GrantPersistence.LoadResult reloaded = new GrantPersistence(path.toFile())
                .load(GrantRecord.MODE_SHELL);
        assertEquals(1, reloaded.records.size());
        assertTrue(reloaded.records.get(0).packageName.equals("app.current"));
    }

    private static void assertEquals(int expected, int actual) {
        if (expected != actual) throw new AssertionError(expected + " != " + actual);
    }

    private static void assertTrue(boolean value) {
        if (!value) throw new AssertionError("expected true");
    }
}
