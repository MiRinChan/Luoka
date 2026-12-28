package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class ServerConfigTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        // Default: deliverAllCompatibleClients enabled when no authorities specified.
        ServerConfig empty = ServerConfig.parse(new String[0], null);
        require(empty.deliverAllCompatibleClients, "empty args should default to --all");
        require(empty.explicitAuthorities.isEmpty(), "empty args should have no explicit authorities");
        require(empty.redeliverIntervalMs == ServerConfig.DEFAULT_REDELIVER_INTERVAL_MS,
                "default redeliver interval");
        require(empty.permissionRequestTimeoutNanos
                == ServerConfig.DEFAULT_PERMISSION_REQUEST_TIMEOUT_NANOS,
                "default permission timeout");

        // Explicit authority disables automatic --all unless --all is also given.
        ServerConfig explicit = ServerConfig.parse(
                new String[]{"--authority=com.example.shizuku", "--grants=/tmp/g.txt",
                        "--redeliver-ms=1200", "--permission-timeout-ms=5000",
                        "--fail-persistence", "--test-remote-copy-fd-reject"}, null);
        require(!explicit.deliverAllCompatibleClients,
                "explicit authority alone should not force deliverAll");
        require(explicit.explicitAuthorities.size() == 1
                && "com.example.shizuku".equals(explicit.explicitAuthorities.get(0)),
                "explicit authority parsed");
        require("/tmp/g.txt".equals(explicit.grantsFile), "grants file parsed");
        require(explicit.redeliverIntervalMs == 1200, "redeliver interval parsed");
        require(explicit.permissionRequestTimeoutNanos == TimeUnit.MILLISECONDS.toNanos(5000),
                "permission timeout parsed");
        require(explicit.failPersistence, "fail-persistence flag parsed");
        require(explicit.testRejectRemoteCopyFds, "test-remote-copy-fd-reject flag parsed");

        // Positional compatibility: first positional = authority, second = grants file.
        List<String> warnings = new ArrayList<>();
        ServerConfig positional = ServerConfig.parse(
                new String[]{"com.pos.shizuku", "/tmp/pos.txt", "extra",
                        "--permission-timeout-ms=50", "--redeliver-ms=bad",
                        "--redeliver-ms=-10", "--redeliver-ms=0", "--redeliver-ms=50",
                        "--unknown"},
                warnings::add);
        require(positional.explicitAuthorities.size() == 1
                && "com.pos.shizuku".equals(positional.explicitAuthorities.get(0)),
                "positional authority parsed");
        require("/tmp/pos.txt".equals(positional.grantsFile), "positional grants file parsed");
        require(positional.permissionRequestTimeoutNanos
                == ServerConfig.DEFAULT_PERMISSION_REQUEST_TIMEOUT_NANOS,
                "below-minimum permission timeout must be rejected");
        require(positional.redeliverIntervalMs == ServerConfig.DEFAULT_REDELIVER_INTERVAL_MS,
                "invalid, negative, zero, or sub-floor redeliver-ms must keep default");
        require(warnings.size() == 7, "invalid/unknown options should log warnings");

        System.out.println("ServerConfigTest passed");
    }
}
