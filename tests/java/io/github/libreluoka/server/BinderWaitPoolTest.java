package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.List;

public final class BinderWaitPoolTest {
    public static void main(String[] args) {
        List<Integer> limits = new ArrayList<>();
        BinderWaitPool pool = new BinderWaitPool(limits::add);
        int peak = 80;
        int changes = 0;
        for (int round = 0; round < 3; round++) {
            for (int i = 1; i <= peak; i++) {
                pool.enter();
                int max = limits.isEmpty() ? 15 : limits.get(limits.size() - 1);
                if (max - i < 8) throw new AssertionError("no capacity for control calls");
            }
            for (int i = 0; i < peak; i++) pool.leave();
            if (round == 0) changes = limits.size();
            if (limits.size() != changes) throw new AssertionError("capacity grew on repeated load");
        }
        if (changes == 0 || changes >= peak) throw new AssertionError("expected batched growth");

        // Failed platform calls must not be counted as successful reservations.
        List<Integer> attempts = new ArrayList<>();
        BinderWaitPool retry = new BinderWaitPool(limit -> {
            attempts.add(limit);
            if (attempts.size() == 1) throw new IllegalStateException("unavailable");
        });
        int entered = 0;
        try {
            while (entered < 32) {
                retry.enter();
                entered++;
            }
            throw new AssertionError("platform failure was ignored");
        } catch (IllegalStateException expected) {
            if (!"unavailable".equals(expected.getMessage())) throw expected;
        }
        retry.enter();
        if (attempts.size() != 2 || !attempts.get(0).equals(attempts.get(1))) {
            throw new AssertionError("failed resize was not retried");
        }
        for (int i = 0; i <= entered; ++i) retry.leave();
        if (!retry.diagnostics().startsWith("processWaits=0 ")) {
            throw new AssertionError("failed resize leaked a waiter");
        }
    }
}
