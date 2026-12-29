package io.github.libreluoka.server;

import java.util.function.Consumer;

/**
 * Drives periodic Binder redelivery, resolving a fresh ActivityManager service
 * reference on every attempt so system_server restarts do not pin a dead binder.
 */
final class ProviderRedeliveryLoop {
    @FunctionalInterface
    interface ServiceSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    interface DeliveryAction<T> {
        void deliver(T service) throws Exception;
    }

    private ProviderRedeliveryLoop() {}

    static <T> boolean runOnce(ServiceSupplier<T> serviceSupplier,
            DeliveryAction<T> deliveryAction, Consumer<String> errorLogger) {
        try {
            T service = serviceSupplier.get();
            deliveryAction.deliver(service);
            return true;
        } catch (Exception error) {
            if (errorLogger != null) {
                errorLogger.accept("provider redelivery failed: " + error.getMessage());
            }
            return false;
        }
    }

    static <T> Thread start(long intervalMs, ServiceSupplier<T> serviceSupplier,
            DeliveryAction<T> deliveryAction, Consumer<String> errorLogger) {
        return start(intervalMs, false, serviceSupplier, deliveryAction, errorLogger);
    }

    static <T> Thread start(long intervalMs, boolean immediateFirstPass,
            ServiceSupplier<T> serviceSupplier, DeliveryAction<T> deliveryAction,
            Consumer<String> errorLogger) {
        long safeIntervalMs = Math.max(100L, intervalMs);
        Thread thread = new Thread(() -> {
            boolean first = immediateFirstPass;
            while (!Thread.currentThread().isInterrupted()) {
                if (first) {
                    first = false;
                } else {
                    try {
                        Thread.sleep(safeIntervalMs);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                runOnce(serviceSupplier, deliveryAction, errorLogger);
            }
        }, "provider-redelivery");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
