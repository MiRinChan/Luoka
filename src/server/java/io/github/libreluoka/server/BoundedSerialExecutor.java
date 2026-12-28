package io.github.libreluoka.server;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class BoundedSerialExecutor implements AutoCloseable {
    private final ThreadPoolExecutor executor;

    BoundedSerialExecutor(int queueCapacity, String threadName) {
        if (queueCapacity < 1) throw new IllegalArgumentException("queueCapacity must be positive");
        executor = new ThreadPoolExecutor(
                1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                task -> {
                    Thread thread = new Thread(task, threadName);
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    void execute(Runnable task) {
        if (task == null) throw new NullPointerException("task");
        executor.execute(task);
    }

    boolean tryExecute(Runnable task) {
        try {
            execute(task);
            return true;
        } catch (RejectedExecutionException ignored) {
            return false;
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
