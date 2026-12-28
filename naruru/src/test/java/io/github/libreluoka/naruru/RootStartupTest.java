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
    public void disabledRootStartupSkipsStagingAndShell() throws Exception {
        Path files = temporary.newFolder().toPath();
        FakeHost host = new FakeHost(files);
        host.enabled = false;

        RootStartup.runWith(host);

        assertFalse(host.shellOpened);
        assertTrue(host.records.isEmpty());
        assertEquals(0, files.toFile().list().length);
    }

    @Test
    public void successfulStartupCleansStagingDirectory() throws Exception {
        Path files = temporary.newFolder().toPath();
        FakeHost host = new FakeHost(files);
        host.shellOutput = "[Luoka] Server ready in background: pid=1234";

        RootStartup.runWith(host);

        assertTrue(host.shellOpened);
        assertTrue(host.executedCommand.contains(" --background --all --if-stopped --app-files="));
        assertTrue(host.records.get(host.records.size() - 1)
                .contains("Automatic root startup exit=0"));
        assertTrue(host.records.get(host.records.size() - 1)
                .contains("Server ready in background: pid=1234"));
        assertEquals(0, files.toFile().list().length);
    }

    @Test
    public void deniedRootMissingAbiAssetFailureAndNonZeroExitCleanStaging() throws Exception {
        Path files = temporary.newFolder().toPath();

        // 1. Root denied
        FakeHost denied = new FakeHost(files);
        denied.isRoot = false;
        RootStartup.runWith(denied);
        assertTrue(denied.records.get(denied.records.size() - 1)
                .contains("Root permission is unavailable"));
        assertEquals(0, files.toFile().list().length);

        // 2. Missing ABI
        FakeHost noAbi = new FakeHost(files);
        noAbi.abi = null;
        RootStartup.runWith(noAbi);
        assertTrue(noAbi.records.get(noAbi.records.size() - 1)
                .contains("No compatible root server ABI"));
        assertEquals(0, files.toFile().list().length);

        // 3. Asset copy I/O failure
        FakeHost copyFail = new FakeHost(files);
        copyFail.failOnAsset = "libreluoka_hybrid.dex";
        RootStartup.runWith(copyFail);
        assertTrue(copyFail.records.get(copyFail.records.size() - 1)
                .contains("copy error"));
        assertEquals(0, files.toFile().list().length);

        // 4. Non-zero shell exit
        FakeHost nonzero = new FakeHost(files);
        nonzero.exitCode = 5;
        nonzero.shellOutput = "[Luoka] ERROR: cannot stop existing server";
        RootStartup.runWith(nonzero);
        assertTrue(nonzero.records.get(nonzero.records.size() - 1)
                .contains("Automatic root startup exit=5"));
        assertEquals(0, files.toFile().list().length);
    }

    private static final class FakeHost implements RootStartup.Host {
        final Path filesDir;
        final List<String> records = new ArrayList<>();
        boolean enabled = true;
        String abi = "arm64-v8a";
        String failOnAsset;
        boolean shellOpened;
        boolean isRoot = true;
        int exitCode = 0;
        String shellOutput = "";
        String executedCommand = "";

        FakeHost(Path filesDir) {
            this.filesDir = filesDir;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public Path filesDir() {
            return filesDir;
        }

        @Override
        public long nowMillis() {
            return 1_700_000_000_000L;
        }

        @Override
        public String selectAbi() {
            return abi;
        }

        @Override
        public void copyAsset(String asset, File destination) throws IOException {
            if (asset.endsWith(String.valueOf(failOnAsset))) {
                throw new IOException("copy error for " + asset);
            }
            Files.write(destination.toPath(), asset.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public RootStartup.ShellSession openShell() {
            shellOpened = true;
            return new RootStartup.ShellSession() {
                @Override
                public boolean isRoot() {
                    return isRoot;
                }

                @Override
                public int exec(String command, List<String> output) {
                    executedCommand = command;
                    if (!shellOutput.isEmpty()) output.add(shellOutput);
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
    }
}
