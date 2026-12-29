package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RootStartupTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void disabledRootStartupSkipsShell() throws Exception {
        FakeHost host = new FakeHost(createStarter());
        host.enabled = false;

        RootStartup.runWith(host);

        assertFalse(host.shellOpened);
        assertTrue(host.records.isEmpty());
    }

    @Test
    public void successfulStartupInvokesNativeStarterBinaryDirectly() throws Exception {
        File starter = createStarter();
        FakeHost host = new FakeHost(starter);
        host.shellOutput = "[Luoka] Server ready in background: pid=1234";

        assertTrue(RootStartup.runWith(host));

        assertTrue(host.shellOpened);
        assertTrue(host.executedCommand.contains(RootStartup.quote(starter.getAbsolutePath())));
        assertTrue(host.executedCommand.contains(" --background --all --if-stopped"));
        assertFalse(host.executedCommand.contains("start.sh"));
        assertFalse(host.executedCommand.contains("--app-files="));
        assertTrue(host.records.get(host.records.size() - 1)
                .contains("Automatic root startup exit=0"));
        assertTrue(host.records.get(host.records.size() - 1)
                .contains("Server ready in background: pid=1234"));
    }

    @Test
    public void deniedRootMissingStarterAndNonZeroExitFailCleanly() throws Exception {
        // 1. Root denied
        FakeHost denied = new FakeHost(createStarter());
        denied.isRoot = false;
        assertFalse(RootStartup.runWith(denied));
        assertTrue(denied.records.get(denied.records.size() - 1)
                .contains("Root permission is unavailable"));

        // 2. Missing starter binary
        FakeHost missing = new FakeHost(null);
        assertFalse(RootStartup.runWith(missing));
        assertTrue(missing.records.get(missing.records.size() - 1)
                .contains("Native starter binary is unavailable"));

        // 3. Non-zero exit
        FakeHost nonzero = new FakeHost(createStarter());
        nonzero.exitCode = 5;
        nonzero.shellOutput = "[Luoka] ERROR: cannot stop existing server";
        assertFalse(RootStartup.runWith(nonzero));
        assertTrue(nonzero.records.get(nonzero.records.size() - 1)
                .contains("Automatic root startup exit=5"));
    }

    @Test
    public void transientRootFailuresRecoverOnRetry() throws Exception {
        File starter = createStarter();
        FakeHost rootRetry = new FakeHost(starter);
        rootRetry.throwOnOpenCount = 1;
        rootRetry.nonRootCount = 1;
        rootRetry.shellOutput = "[Luoka] Server ready in background: pid=99";
        assertTrue(RootStartup.runWith(rootRetry, true));
        assertEquals(3, rootRetry.openAttempts);
        assertEquals(List.of(2000L, 5000L), rootRetry.sleeps);
        assertTrue(rootRetry.executedCommand.contains("[ -x /system/bin/timeout ]"));
        assertTrue(rootRetry.executedCommand.contains("/system/bin/timeout 35 "));
    }

    @Test
    public void transientExitCodesRetryWhilePermanentExitCodesStop() throws Exception {
        FakeHost transientHost = new FakeHost(createStarter());
        transientHost.exitSequence = List.of(4, 7, 0);
        assertTrue(RootStartup.runWith(transientHost, true));
        assertEquals(3, transientHost.execAttempts);
        assertEquals(List.of(2000L, 5000L), transientHost.sleeps);

        FakeHost permanentHost = new FakeHost(createStarter());
        permanentHost.exitSequence = List.of(5, 0);
        assertFalse(RootStartup.runWith(permanentHost, true));
        assertEquals(1, permanentHost.execAttempts);
        assertTrue(permanentHost.sleeps.isEmpty());
    }

    @Test
    public void noRetryModeUsesFastTimeoutAndSingleAttempt() throws Exception {
        FakeHost host = new FakeHost(createStarter());
        host.exitSequence = List.of(4);
        assertFalse(RootStartup.runWith(host, false));
        assertEquals(1, host.execAttempts);
        assertTrue(host.sleeps.isEmpty());
        assertTrue(host.executedCommand.contains("[ -x /system/bin/timeout ]"));
        assertTrue(host.executedCommand.contains("/system/bin/timeout 7 "));
    }

    @Test
    public void runQueueRerunsOnceOnFailureAndStopsWithLatestStartId() {
        RootStartupService.RunQueue queue = new RootStartupService.RunQueue();
        assertTrue(queue.onRequest(1));
        assertFalse(queue.onRequest(2));
        assertEquals(-1, queue.onAttemptFinished(false));
        assertEquals(2, queue.onAttemptFinished(false));

        assertTrue(queue.onRequest(3));
        assertFalse(queue.onRequest(4));
        assertEquals(4, queue.onAttemptFinished(true));

        assertTrue(queue.onRequest(5));
        assertEquals(5, queue.onStartFailed());
        assertTrue(queue.onRequest(6));
        assertEquals(6, queue.onAttemptFinished(true));

        assertTrue(queue.onRequest(7, true, true));
        assertFalse(queue.onRequest(8, false, false));
        assertEquals(-1, queue.onAttemptFinished(false));
        RootStartupService.RunRequest latest = queue.currentRequest();
        assertEquals(8, latest.startId);
        assertFalse(latest.isBootStart);
        assertFalse(latest.isLockedBoot);
    }

    @Test
    public void replaceRunningProceedsEvenWhenBootAutoStartIsDisabled() throws Exception {
        FakeHost host = new FakeHost(createStarter());
        host.enabled = false;
        host.appVersion = 7L;
        host.shellOutput = "[Luoka] Server ready in background: pid=42";

        assertTrue(RootStartup.runWith(host, true, true));
        assertTrue(host.shellOpened);
        assertFalse(host.executedCommand.contains("--if-stopped"));
        assertTrue(host.executedCommand.contains("--version-code=7"));
    }

    @Test
    public void quoteEscapesEmbeddedSingleQuotes() {
        assertEquals("'simple'", RootStartup.quote("simple"));
        assertEquals("'/tmp/a'\\''b/libluoka_starter.so'",
                RootStartup.quote("/tmp/a'b/libluoka_starter.so"));
    }

    private File createStarter() throws IOException {
        Path file = temporary.newFolder().toPath().resolve("libluoka_starter.so");
        Files.write(file, "ELF".getBytes(StandardCharsets.UTF_8));
        return file.toFile();
    }

    private static final class FakeHost implements RootStartup.Host {
        final File starter;
        final List<String> records = new ArrayList<>();
        final List<Long> sleeps = new ArrayList<>();
        boolean enabled = true;
        boolean shellOpened;
        boolean isRoot = true;
        int throwOnOpenCount;
        int nonRootCount;
        int openAttempts;
        int execAttempts;
        int exitCode = 0;
        long appVersion = -1L;
        List<Integer> exitSequence;
        String shellOutput = "";
        String executedCommand = "";

        FakeHost(File starter) {
            this.starter = starter;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public File starterFile() {
            return starter;
        }

        @Override
        public long appVersionCode() {
            return appVersion;
        }

        @Override
        public RootStartup.ShellSession openShell() {
            shellOpened = true;
            int index = openAttempts++;
            if (index < throwOnOpenCount) {
                throw new RuntimeException("su daemon not ready");
            }
            boolean rootForAttempt = isRoot && index >= throwOnOpenCount + nonRootCount;
            return new RootStartup.ShellSession() {
                @Override
                public boolean isRoot() {
                    return rootForAttempt;
                }

                @Override
                public int exec(String command, List<String> output) {
                    int attemptIndex = execAttempts++;
                    executedCommand = command;
                    if (!shellOutput.isEmpty()) output.add(shellOutput);
                    if (exitSequence != null && attemptIndex < exitSequence.size()) {
                        return exitSequence.get(attemptIndex);
                    }
                    return exitCode;
                }

                @Override
                public void close() {}
            };
        }

        @Override
        public void record(String text) {
            records.add(text);
        }

        @Override
        public void warn(String message, Throwable error) {}

        @Override
        public void sleepMillis(long millis) {
            sleeps.add(millis);
        }
    }
}
