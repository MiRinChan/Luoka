package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class ServerConfig {
    static final long DEFAULT_PERMISSION_REQUEST_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(5);
    static final long DEFAULT_REDELIVER_INTERVAL_MS = 5000;

    final List<String> explicitAuthorities = new ArrayList<>();
    boolean deliverAllCompatibleClients = false;
    boolean failPersistence = false;
    boolean testRejectRemoteCopyFds = false;
    String grantsFile = null;
    long redeliverIntervalMs = DEFAULT_REDELIVER_INTERVAL_MS;
    long permissionRequestTimeoutNanos = DEFAULT_PERMISSION_REQUEST_TIMEOUT_NANOS;

    static ServerConfig parse(String[] args, Consumer<String> logger) {
        ServerConfig config = new ServerConfig();
        if (args != null) {
            for (String arg : args) {
                if ("--all".equals(arg)) {
                    config.deliverAllCompatibleClients = true;
                } else if ("--fail-persistence".equals(arg)) {
                    config.failPersistence = true;
                } else if ("--test-remote-copy-fd-reject".equals(arg)) {
                    config.testRejectRemoteCopyFds = true;
                } else if (arg.startsWith("--authority=")) {
                    config.explicitAuthorities.add(arg.substring("--authority=".length()));
                } else if (arg.startsWith("--grants=")) {
                    config.grantsFile = arg.substring("--grants=".length());
                } else if (arg.startsWith("--redeliver-ms=")) {
                    try {
                        long millis = Long.parseLong(
                                arg.substring("--redeliver-ms=".length()));
                        if (millis < 100) throw new NumberFormatException("below minimum");
                        config.redeliverIntervalMs = millis;
                    } catch (NumberFormatException e) {
                        if (logger != null) logger.accept("invalid --redeliver-ms value: " + arg);
                    }
                } else if (arg.startsWith("--permission-timeout-ms=")) {
                    try {
                        long millis = Long.parseLong(
                                arg.substring("--permission-timeout-ms=".length()));
                        if (millis < 100) throw new NumberFormatException("below minimum");
                        config.permissionRequestTimeoutNanos =
                                TimeUnit.MILLISECONDS.toNanos(millis);
                    } catch (NumberFormatException e) {
                        if (logger != null) {
                            logger.accept("invalid --permission-timeout-ms value: " + arg);
                        }
                    }
                } else if (arg.startsWith("--")) {
                    if (logger != null) logger.accept("ignoring unknown option: " + arg);
                } else if (config.explicitAuthorities.isEmpty()) {
                    // Backward-compatible positional authority.
                    config.explicitAuthorities.add(arg);
                } else if (config.grantsFile == null) {
                    // Backward-compatible positional grants file.
                    config.grantsFile = arg;
                } else {
                    if (logger != null) logger.accept("ignoring extra positional argument: " + arg);
                }
            }
        }
        if (config.explicitAuthorities.isEmpty() && !config.deliverAllCompatibleClients) {
            config.deliverAllCompatibleClients = true;
        }
        return config;
    }
}
