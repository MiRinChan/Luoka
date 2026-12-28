package io.github.libreluoka.server;

import java.util.Arrays;

public final class RishCommandTest {
    public static void main(String[] args) {
        check(Arrays.equals(RishCommand.command(new String[]{"-c", "printf ok"}),
                new String[]{"/system/bin/sh", "-c", "printf ok"}), "default shell command");
        check(Arrays.equals(RishCommand.command(new String[]{"exec", "/system/bin/mksh", "-l"}),
                new String[]{"/system/bin/mksh", "-l"}), "explicit shell command");
        expectRejected(() -> RishCommand.command(new String[]{"exec"}));
        expectRejected(() -> RishCommand.command(new String[]{null}));
        expectRejected(() -> RishCommand.directory("relative"));
        check(RishCommand.directory("") == null, "empty cwd should use server default");
        check("/".equals(RishCommand.accessibleDirectory("/")),
                "root cwd should be accessible");
        check(RishCommand.accessibleDirectory("/libreluoka/no/such/rish/cwd") == null,
                "inaccessible cwd should use server default");
        check(RishCommand.environment(new String[]{"A=B"}, false) == null,
                "shell mode should discard client environment by default");
        check(Arrays.equals(RishCommand.environment(
                        new String[]{"A=B", "RISH_PRESERVE_ENV=1"}, false),
                new String[]{"A=B", "RISH_PRESERVE_ENV=1"}), "shell override should preserve env");
        check(RishCommand.environment(new String[]{"RISH_PRESERVE_ENV=0"}, true) == null,
                "root override should discard client environment");
        String[] root = {"A=B"};
        String[] copied = RishCommand.environment(root, true);
        check(copied != root && Arrays.equals(copied, root), "preserved env must be copied");
        System.out.println("RishCommandTest passed");
    }

    private static void expectRejected(Runnable call) {
        try {
            call.run();
            throw new AssertionError("invalid rish input accepted");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
