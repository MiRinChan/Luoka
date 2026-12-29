package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

final class OwnedChildController {
    static final int MAX_TOTAL_CHILDREN = 256;
    static final int MAX_CHILDREN_PER_OWNER = 64;
    static final int MAX_COMPLETED_ENDPOINTS = 256;
    static final int MAX_COMPLETED_ENDPOINTS_PER_OWNER = 64;
    interface Child {
        void cleanup(boolean terminate);

        default void signalTerminate() {}
    }

    static final class OwnerToken {
        private OwnerToken() {}
    }

    private final Executor cleanupExecutor;
    private final Set<OwnerToken> activeOwners = Collections.newSetFromMap(
            new IdentityHashMap<OwnerToken, Boolean>());
    private final Map<OwnerToken, Set<Child>> childrenByOwner = new IdentityHashMap<>();
    private final Map<Child, OwnerToken> ownerByChild = new IdentityHashMap<>();
    private final Map<OwnerToken, Set<Child>> completedByOwner = new IdentityHashMap<>();
    private final Map<Child, OwnerToken> ownerByCompleted = new IdentityHashMap<>();
    private final List<Child> completedOrder = new ArrayList<>();

    OwnedChildController() {
        this(Runnable::run);
    }

    OwnedChildController(Executor cleanupExecutor) {
        this.cleanupExecutor = cleanupExecutor == null ? Runnable::run : cleanupExecutor;
    }

    synchronized OwnerToken newOwner() {
        OwnerToken owner = new OwnerToken();
        activeOwners.add(owner);
        return owner;
    }

    synchronized boolean register(OwnerToken owner, Child child) {
        if (owner == null || child == null || !activeOwners.contains(owner)) return false;
        if (ownerByChild.size() >= MAX_TOTAL_CHILDREN) return false;
        Set<Child> owned = childrenByOwner.get(owner);
        if (owned != null && owned.size() >= MAX_CHILDREN_PER_OWNER) return false;
        if (ownerByChild.containsKey(child)) {
            throw new IllegalStateException("child is already registered");
        }
        childrenByOwner.computeIfAbsent(owner,
                ignored -> Collections.newSetFromMap(new IdentityHashMap<>())).add(child);
        ownerByChild.put(child, owner);
        return true;
    }

    void cleanupOwner(OwnerToken owner) {
        List<Child> children = takeOwner(owner);
        if (children.isEmpty()) return;
        cleanupExecutor.execute(() -> cleanup(children, true));
    }

    boolean processExited(Child child) {
        List<Child> evicted = new ArrayList<>();
        synchronized (this) {
            OwnerToken owner = removeActiveChild(child);
            if (owner == null) return false;
            if (activeOwners.contains(owner)) {
                completedByOwner.computeIfAbsent(owner,
                        ignored -> Collections.newSetFromMap(new IdentityHashMap<>())).add(child);
                ownerByCompleted.put(child, owner);
                completedOrder.add(child);
                while (completedByOwner.get(owner).size() > MAX_COMPLETED_ENDPOINTS_PER_OWNER) {
                    Child oldest = oldestCompletedForOwner(owner);
                    if (oldest == null) break;
                    removeCompleted(oldest);
                    evicted.add(oldest);
                }
                while (ownerByCompleted.size() > MAX_COMPLETED_ENDPOINTS) {
                    Child oldest = completedOrder.get(0);
                    removeCompleted(oldest);
                    evicted.add(oldest);
                }
            }
        }
        cleanup(evicted, false);
        return true;
    }

    boolean destroyChild(Child child) {
        Child removed = takeChild(child);
        if (removed == null) return false;
        removed.cleanup(true);
        return true;
    }

    void cleanupAll() {
        List<Child> children;
        synchronized (this) {
            children = new ArrayList<>(ownerByChild.keySet());
            children.addAll(ownerByCompleted.keySet());
            ownerByChild.clear();
            childrenByOwner.clear();
            ownerByCompleted.clear();
            completedByOwner.clear();
            completedOrder.clear();
            activeOwners.clear();
        }
        cleanup(children, true);
    }

    synchronized boolean isInternalTarget(Object target) {
        return ownerByChild.containsKey(target) || ownerByCompleted.containsKey(target);
    }

    synchronized int size() {
        return ownerByChild.size();
    }

    synchronized int completedSize() {
        return ownerByCompleted.size();
    }

    private synchronized List<Child> takeOwner(OwnerToken owner) {
        activeOwners.remove(owner);
        Set<Child> owned = childrenByOwner.remove(owner);
        Set<Child> completed = completedByOwner.remove(owner);
        if ((owned == null || owned.isEmpty())
                && (completed == null || completed.isEmpty())) {
            return Collections.emptyList();
        }
        List<Child> children = owned == null
                ? new ArrayList<>() : new ArrayList<>(owned);
        for (Child child : children) ownerByChild.remove(child);
        if (completed != null) {
            for (Child child : completed) {
                ownerByCompleted.remove(child);
                removeIdentity(completedOrder, child);
                children.add(child);
            }
        }
        return children;
    }

    private synchronized Child takeChild(Child child) {
        OwnerToken owner = removeActiveChild(child);
        if (owner != null) return child;
        return removeCompleted(child) == null ? null : child;
    }

    private OwnerToken removeActiveChild(Child child) {
        OwnerToken owner = ownerByChild.remove(child);
        if (owner == null) return null;
        Set<Child> owned = childrenByOwner.get(owner);
        if (owned != null) {
            owned.remove(child);
            if (owned.isEmpty()) childrenByOwner.remove(owner);
        }
        return owner;
    }

    private OwnerToken removeCompleted(Child child) {
        OwnerToken owner = ownerByCompleted.remove(child);
        if (owner == null) return null;
        Set<Child> completed = completedByOwner.get(owner);
        if (completed != null) {
            completed.remove(child);
            if (completed.isEmpty()) completedByOwner.remove(owner);
        }
        removeIdentity(completedOrder, child);
        return owner;
    }

    private Child oldestCompletedForOwner(OwnerToken owner) {
        for (Child child : completedOrder) {
            if (ownerByCompleted.get(child) == owner) return child;
        }
        return null;
    }

    private static void removeIdentity(List<Child> values, Child target) {
        for (int index = 0; index < values.size(); index++) {
            if (values.get(index) == target) {
                values.remove(index);
                return;
            }
        }
    }

    private static void cleanup(List<Child> children, boolean terminate) {
        if (terminate && children.size() > 1) {
            for (Child child : children) {
                try {
                    child.signalTerminate();
                } catch (RuntimeException ignored) {
                }
            }
        }
        RuntimeException firstFailure = null;
        for (Child child : children) {
            try {
                child.cleanup(terminate);
            } catch (RuntimeException error) {
                if (firstFailure == null) firstFailure = error;
            }
        }
        if (firstFailure != null) throw firstFailure;
    }
}
