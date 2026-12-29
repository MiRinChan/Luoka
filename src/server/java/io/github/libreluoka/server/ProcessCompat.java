package io.github.libreluoka.server;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/**
 * Pure-Java {@link Process} compatibility helpers for Android API 24–25 where
 * {@code Process.isAlive()}, {@code Process.waitFor(long, TimeUnit)}, and
 * {@code Process.destroyForcibly()} do not exist. Runs natively on API 26+ and host JVMs.
 */
final class ProcessCompat {
    private static final Method WAIT_FOR_TIMEOUT =
            findMethod("waitFor", long.class, TimeUnit.class);
    private static final Method DESTROY_FORCIBLY = findMethod("destroyForcibly");

    private ProcessCompat() {}

    static boolean isAlive(Process process) {
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException running) {
            return true;
        }
    }

    // Polling and reading an exit code never occupy a blocking Binder wait slot.
    static boolean mayBlock(Process process, long timeout) {
        return timeout > 0 && isAlive(process);
    }

    static boolean waitFor(Process process, long timeout, TimeUnit unit)
            throws InterruptedException {
        if (timeout <= 0) return !isAlive(process);
        if (WAIT_FOR_TIMEOUT != null) {
            try {
                return (Boolean) WAIT_FOR_TIMEOUT.invoke(process, timeout, unit);
            } catch (InvocationTargetException wrapped) {
                Throwable cause = wrapped.getCause();
                if (cause instanceof InterruptedException) {
                    throw (InterruptedException) cause;
                }
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw new IllegalStateException("Process.waitFor failed", cause);
            } catch (IllegalAccessException unexpected) {
                // Fall through to polling implementation.
            }
        }
        long startNanos = System.nanoTime();
        long remainingNanos = unit.toNanos(timeout);
        do {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException running) {
                if (remainingNanos > 0) {
                    long sleepMillis = Math.min(
                            TimeUnit.NANOSECONDS.toMillis(remainingNanos) + 1L, 10L);
                    Thread.sleep(sleepMillis);
                }
            }
            remainingNanos = unit.toNanos(timeout) - (System.nanoTime() - startNanos);
        } while (remainingNanos > 0);
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException running) {
            return false;
        }
    }

    static void destroyForcibly(Process process) {
        if (DESTROY_FORCIBLY != null) {
            try {
                DESTROY_FORCIBLY.invoke(process);
                return;
            } catch (ReflectiveOperationException ignored) {
                // Fall through to Process.destroy().
            }
        }
        process.destroy();
    }

    private static Method findMethod(String name, Class<?>... parameterTypes) {
        try {
            return Process.class.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }
}
