package io.github.libreluoka.server;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class GrantStoreTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        GrantStore store = new GrantStore();

        // Unknown record fails closed.
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "unknown grant must fail closed");

        // Exact 5-tuple match across userId, uid, package, digest, and serverMode.
        GrantRecord allowShell = new GrantRecord(
                0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_ALLOWED);
        store.updateExact(allowShell);
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_ALLOWED,
                "exact identity must be allowed");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:bbb",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "changed signing digest must fail closed");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_ROOT) == GrantStore.DECISION_UNKNOWN_DENIED,
                "root mode must be isolated from shell mode");
        require(store.checkAttachPermission(10, 1010200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "different userId must be isolated");

        // Unknown server mode must fail closed, never default to Shell.
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa", 99)
                == GrantStore.DECISION_UNKNOWN_DENIED,
                "invalid server mode must fail closed");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa", -1)
                == GrantStore.DECISION_UNKNOWN_DENIED,
                "negative server mode must fail closed");

        // One-time flags must never be stored in the durable store.
        GrantRecord oneTime = new GrantRecord(
                0, 10201, "com.example.once", "sha256:ccc",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_ONE_TIME);
        store.updateExact(oneTime);
        require(store.checkAttachPermission(0, 10201, "com.example.once", "sha256:ccc",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "one-time grant must not be persisted in durable store");

        // Denied and Hidden decisions map accurately.
        store.updateExact(new GrantRecord(0, 10202, "com.example.denied", "sha256:ddd",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_DENIED));
        store.updateExact(new GrantRecord(0, 10203, "com.example.hidden", "sha256:eee",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_HIDDEN));
        require(store.checkAttachPermission(0, 10202, "com.example.denied", "sha256:ddd",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_DENIED,
                "denied grant must return DECISION_DENIED");
        require(store.checkAttachPermission(0, 10203, "com.example.hidden", "sha256:eee",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_HIDDEN,
                "hidden grant must return DECISION_HIDDEN");

        // replaceForUidMode replaces only matching (userId, uid, serverMode) and validates scope.
        GrantRecord rootRecord = new GrantRecord(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_ROOT, GrantRecord.FLAG_ALLOWED);
        store.updateExact(rootRecord);
        GrantRecord replacementShell = new GrantRecord(0, 10200, "com.example.app", "sha256:new",
                GrantRecord.MODE_SHELL, GrantRecord.FLAG_DENIED);
        store.replaceForUidMode(0, 10200, GrantRecord.MODE_SHELL,
                Collections.singletonList(replacementShell));
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "stale shell digest must be removed by replaceForUidMode");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:new",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_DENIED,
                "replacement shell grant must be active");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_ROOT) == GrantStore.DECISION_ALLOWED,
                "root grant must remain intact when replacing shell grants");

        // Scope mismatch in replaceForUidMode throws without mutating store.
        boolean rejected = false;
        try {
            store.replaceForUidMode(0, 10200, GrantRecord.MODE_SHELL,
                    Arrays.asList(replacementShell, oneTime));
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        require(rejected, "replaceForUidMode must reject scope mismatch or one-time grant");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:new",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_DENIED,
                "failed replaceForUidMode must leave existing snapshot untouched");

        // removePackage purges all modes for (userId, uid, package).
        store.removePackage(0, 10200, "com.example.app");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:new",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_UNKNOWN_DENIED,
                "removePackage must remove shell entry");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_ROOT) == GrantStore.DECISION_UNKNOWN_DENIED,
                "removePackage must remove root entry");

        // loadAll replaces entire snapshot and filters out invalid/one-time records.
        store.loadAll(Arrays.asList(allowShell, oneTime,
                new GrantRecord(0, 10204, "com.example.badmode", "sha256:fff", 7,
                        GrantRecord.FLAG_ALLOWED)));
        require(store.size() == 1, "loadAll must keep only valid durable records");
        require(store.checkAttachPermission(0, 10200, "com.example.app", "sha256:aaa",
                GrantRecord.MODE_SHELL) == GrantStore.DECISION_ALLOWED,
                "loadAll must publish valid durable records");

        // Wire flag conversions and precedence (Hidden > Denied > Allowed, unknown -> Denied).
        require(GrantStore.grantFlagsFromManagerWire(0) == GrantRecord.FLAG_DENIED,
                "zero wire flag must fail closed to denied");
        require(GrantStore.grantFlagsFromManagerWire(GrantStore.MANAGER_WIRE_FLAG_ALLOWED)
                == GrantRecord.FLAG_ALLOWED, "allowed bit must map to FLAG_ALLOWED");
        require(GrantStore.grantFlagsFromManagerWire(
                GrantStore.MANAGER_WIRE_FLAG_ALLOWED | GrantStore.MANAGER_WIRE_FLAG_DENIED)
                == GrantRecord.FLAG_DENIED, "denied bit must override allowed bit");
        require(GrantStore.grantFlagsFromManagerWire(
                GrantStore.MANAGER_WIRE_FLAG_ALLOWED | GrantStore.MANAGER_WIRE_FLAG_DENIED
                        | GrantStore.MANAGER_WIRE_FLAG_HIDDEN)
                == GrantRecord.FLAG_HIDDEN, "hidden bit must override denied and allowed bits");
        require(GrantStore.managerWireFlagFromDecision(GrantStore.DECISION_ALLOWED)
                == GrantStore.MANAGER_WIRE_FLAG_ALLOWED, "allowed decision wire bit");
        require(GrantStore.managerWireFlagFromDecision(GrantStore.DECISION_ALLOWED_ONE_TIME)
                == GrantStore.MANAGER_WIRE_FLAG_ALLOWED, "one-time decision wire bit");
        require(GrantStore.managerWireFlagFromDecision(GrantStore.DECISION_DENIED)
                == GrantStore.MANAGER_WIRE_FLAG_DENIED, "denied decision wire bit");
        require(GrantStore.managerWireFlagFromDecision(GrantStore.DECISION_HIDDEN)
                == GrantStore.MANAGER_WIRE_FLAG_HIDDEN, "hidden decision wire bit");
        require(GrantStore.managerWireFlagFromDecision(GrantStore.DECISION_UNKNOWN_DENIED)
                == GrantStore.MANAGER_WIRE_FLAG_UNKNOWN, "unknown decision wire bit");

        System.out.println("GrantStoreTest passed");
    }
}
