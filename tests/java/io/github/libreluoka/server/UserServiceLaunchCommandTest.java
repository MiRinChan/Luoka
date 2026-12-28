package io.github.libreluoka.server;

import java.util.Arrays;

public final class UserServiceLaunchCommandTest {
    public static void main(String[] args) {
        String[] normal = UserServiceLaunchCommand.build(
                "/system/bin/app_process", "example:worker", "token", "example",
                "example.Service", 10123, 0, "example.shizuku", false);
        check(!Arrays.asList(normal).contains("--debuggable"),
                "normal service must not enable the debug runtime");
        check(!Arrays.asList(normal).contains("--debug-name=example:worker"),
                "normal service must not publish a debug name");

        String[] debug = UserServiceLaunchCommand.build(
                "/system/bin/app_process", "example:worker", "token", "example",
                "example.Service", 10123, 0, "example.shizuku", true);
        String[] prefix = {
                "/system/bin/app_process",
                "-Xcompiler-option",
                "--debuggable",
                "-XjdwpProvider:adbconnection",
                "-XjdwpOptions:suspend=n,server=y",
                "/system/bin",
                "--nice-name=example:worker",
                "io.github.libreluoka.server.LibreLuokaStarter"
        };
        check(Arrays.equals(Arrays.copyOf(debug, prefix.length), prefix),
                "debug VM arguments must precede the app_process directory and main class");
        check("--debug-name=example:worker".equals(debug[debug.length - 1]),
                "debug service must pass its DDM name to the starter");
        System.out.println("UserServiceLaunchCommandTest passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
