package io.github.libreluoka.server;

import java.util.concurrent.TimeUnit;

public final class ProcessCompatTest {
    public static void main(String[] args) throws Exception {
        testExitedProcess();
        testLiveProcessTimeoutAndDestroy();
        System.out.println("all ProcessCompat tests passed");
    }

    private static void testExitedProcess() throws Exception {
        Process process = new ProcessBuilder("/bin/sh", "-c", "exit 0").start();
        if (!ProcessCompat.waitFor(process, 5, TimeUnit.SECONDS)) {
            throw new AssertionError("expected exited process to finish");
        }
        if (ProcessCompat.isAlive(process)) {
            throw new AssertionError("expected exited process not to be alive");
        }
        if (ProcessCompat.mayBlock(process, Long.MAX_VALUE)
                || !ProcessCompat.waitFor(process, 0, TimeUnit.SECONDS)) {
            throw new AssertionError("exited process must be pollable without a permit");
        }
        if (process.exitValue() != 0) {
            throw new AssertionError("unexpected exit code: " + process.exitValue());
        }
    }

    private static void testLiveProcessTimeoutAndDestroy() throws Exception {
        Process process = new ProcessBuilder("/bin/sh", "-c", "exec sleep 30").start();
        try {
            if (ProcessCompat.mayBlock(process, 0)
                    || ProcessCompat.mayBlock(process, Long.MIN_VALUE)
                    || !ProcessCompat.mayBlock(process, 1)
                    || ProcessCompat.waitFor(process, Long.MIN_VALUE, TimeUnit.SECONDS)) {
                throw new AssertionError("only a positive live wait may block");
            }
            if (!ProcessCompat.isAlive(process)) {
                throw new AssertionError("expected sleeping process to be alive");
            }
            if (ProcessCompat.waitFor(process, 50, TimeUnit.MILLISECONDS)) {
                throw new AssertionError("expected timeout for sleeping process");
            }
            ProcessCompat.destroyForcibly(process);
            if (!ProcessCompat.waitFor(process, 5, TimeUnit.SECONDS)) {
                throw new AssertionError("expected forcibly destroyed process to exit");
            }
            if (ProcessCompat.isAlive(process)) {
                throw new AssertionError("expected destroyed process not to be alive");
            }
        } finally {
            ProcessCompat.destroyForcibly(process);
        }
    }
}
