package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class BoundedSerialExecutorTest {
    public static void main(String[] args) throws Exception {
        BoundedSerialExecutor executor = new BoundedSerialExecutor(1, "bounded-test");
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maximumRunning = new AtomicInteger();

        executor.execute(() -> {
            int count = running.incrementAndGet();
            maximumRunning.accumulateAndGet(count, Math::max);
            firstStarted.countDown();
            await(releaseFirst);
            order.add(1);
            running.decrementAndGet();
            finished.countDown();
        });
        require(firstStarted.await(2, TimeUnit.SECONDS), "first task did not start");
        executor.execute(() -> {
            int count = running.incrementAndGet();
            maximumRunning.accumulateAndGet(count, Math::max);
            order.add(2);
            running.decrementAndGet();
            finished.countDown();
        });

        long before = System.nanoTime();
        boolean accepted = executor.tryExecute(() -> order.add(3));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);
        require(!accepted, "full queue accepted a third task");
        require(elapsedMillis < 100, "full queue blocked the submitting thread");
        releaseFirst.countDown();
        require(finished.await(2, TimeUnit.SECONDS), "tasks did not finish");
        require(maximumRunning.get() == 1, "tasks were not serial");
        require(order.equals(List.of(1, 2)), "task order changed: " + order);
        executor.close();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
