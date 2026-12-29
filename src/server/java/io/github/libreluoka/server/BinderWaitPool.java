package io.github.libreluoka.server;

import java.lang.reflect.Method;
import java.util.function.IntConsumer;

/** Accounts for synchronous process waits without queuing work on a second executor. */
final class BinderWaitPool {
    // The app_process pool initially allows 15 kernel workers. Expand before
    // normal transactions (including destroy and closing stdin) can get stuck.
    private static final int RESERVE = 8;
    private static final int STEP = 16;
    private final IntConsumer setMaximum;
    private int capacity = 15;
    private int waiting;
    private int peak;

    BinderWaitPool(IntConsumer setMaximum) {
        this.setMaximum = setMaximum;
    }

    static void setPlatformMaximum(int maximum) {
        try {
            Method setter = Class.forName("com.android.internal.os.BinderInternal")
                    .getMethod("setMaxThreads", int.class);
            setter.invoke(null, maximum);
        } catch (ReflectiveOperationException | LinkageError | SecurityException error) {
            throw new IllegalStateException("Cannot expand the Binder thread pool", error);
        }
    }

    synchronized void enter() {
        if (waiting + RESERVE >= capacity) {
            // libbinder cannot shrink a running pool. Raising the ceiling does
            // not start threads until the driver has transactions for them.
            int next = capacity + STEP;
            setMaximum.accept(next);
            capacity = next;
        }
        peak = Math.max(peak, ++waiting);
    }

    synchronized void leave() {
        --waiting;
    }

    synchronized String diagnostics() {
        return "processWaits=" + waiting + " peakProcessWaits=" + peak
                + " binderMaxThreads=" + capacity;
    }
}
