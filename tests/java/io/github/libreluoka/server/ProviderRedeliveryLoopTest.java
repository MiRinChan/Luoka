package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProviderRedeliveryLoopTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        AtomicInteger supplierCalls = new AtomicInteger();
        List<String> deliveredServices = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        ProviderRedeliveryLoop.ServiceSupplier<String> supplier = () -> {
            int attempt = supplierCalls.incrementAndGet();
            if (attempt == 1) throw new IllegalStateException("system_server restarting");
            return "ams-" + attempt;
        };

        // First attempt fails gracefully and logs error.
        boolean firstOk = ProviderRedeliveryLoop.runOnce(
                supplier, deliveredServices::add, errors::add);
        require(!firstOk, "first attempt should report failure");
        require(deliveredServices.isEmpty(), "failed supplier must not invoke delivery");
        require(errors.size() == 1 && errors.get(0).contains("system_server restarting"),
                "error must be logged");

        // Second and third attempts each fetch a fresh service handle rather than caching.
        boolean secondOk = ProviderRedeliveryLoop.runOnce(
                supplier, deliveredServices::add, errors::add);
        boolean thirdOk = ProviderRedeliveryLoop.runOnce(
                supplier, deliveredServices::add, errors::add);
        require(secondOk && thirdOk, "subsequent attempts must succeed");
        require(deliveredServices.size() == 2
                && "ams-2".equals(deliveredServices.get(0))
                && "ams-3".equals(deliveredServices.get(1)),
                "each iteration must resolve a fresh ActivityManager instance");

        System.out.println("ProviderRedeliveryLoopTest passed");
    }
}
