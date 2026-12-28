package io.github.libreluoka.server;

public final class OwnedChildControllerTest {
    private static final class FakeChild implements OwnedChildController.Child {
        int cleanupCount;
        boolean terminated;

        @Override
        public void cleanup(boolean terminate) {
            cleanupCount++;
            terminated = terminate;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        tracksChildrenByUnforgeableOwnerIdentity();
        naturalExitRetainsEndpointUntilOwnerDeath();
        completedEndpointCanBeDestroyed();
        completedEndpointRetentionIsBounded();
        rejectsPerOwnerLimit();
        rejectsGlobalLimit();
        cleanupAllIsIdempotent();
    }

    private static void tracksChildrenByUnforgeableOwnerIdentity() {
        OwnedChildController controller = new OwnedChildController();
        OwnedChildController.OwnerToken firstOwner = controller.newOwner();
        OwnedChildController.OwnerToken secondOwner = controller.newOwner();
        check(firstOwner != secondOwner, "owner tokens must never be reused");

        FakeChild first = new FakeChild();
        FakeChild second = new FakeChild();
        check(controller.register(firstOwner, first), "active owner must accept a child");
        check(controller.register(secondOwner, second), "second owner must accept a child");

        check(controller.isInternalTarget(first), "registered child must be internal");
        check(controller.size() == 2, "both children must be registered");
        controller.cleanupOwner(firstOwner);
        controller.cleanupOwner(firstOwner);

        check(first.cleanupCount == 1, "owner cleanup must be idempotent");
        check(first.terminated, "owner cleanup must terminate live children");
        check(second.cleanupCount == 0, "owner cleanup must not cross owner identity");
        check(!controller.isInternalTarget(first), "cleaned child must be unregistered");
        check(controller.isInternalTarget(second), "other owner must remain registered");

        check(!controller.register(firstOwner, new FakeChild()),
                "retired owner token must never be reusable");
    }
    private static void rejectsPerOwnerLimit() {
        OwnedChildController controller = new OwnedChildController();
        OwnedChildController.OwnerToken owner = controller.newOwner();
        for (int index = 0; index < OwnedChildController.MAX_CHILDREN_PER_OWNER; index++) {
            check(controller.register(owner, new FakeChild()), "per-owner child registration");
        }
        check(!controller.register(owner, new FakeChild()), "per-owner limit must reject excess child");
    }

    private static void rejectsGlobalLimit() {
        OwnedChildController controller = new OwnedChildController();
        OwnedChildController.OwnerToken[] owners = new OwnedChildController.OwnerToken[4];
        for (int ownerIndex = 0; ownerIndex < owners.length; ownerIndex++) {
            owners[ownerIndex] = controller.newOwner();
            for (int childIndex = 0; childIndex < OwnedChildController.MAX_CHILDREN_PER_OWNER; childIndex++) {
                check(controller.register(owners[ownerIndex], new FakeChild()),
                        "global child registration");
            }
        }
        check(!controller.register(owners[3], new FakeChild()),
                "global limit must reject excess child");
    }


    private static void naturalExitRetainsEndpointUntilOwnerDeath() {
        OwnedChildController controller = new OwnedChildController();
        OwnedChildController.OwnerToken owner = controller.newOwner();
        FakeChild child = new FakeChild();
        check(controller.register(owner, child), "active owner must accept a child");

        check(controller.processExited(child), "registered child must report its process exit");
        check(controller.isInternalTarget(child),
                "an exited remote-process endpoint must remain tied to its owner");
        check(child.cleanupCount == 0,
                "process exit must leave the client-held Binder endpoint usable");
        check(controller.size() == 0, "natural exit must leave the live-process count");
        check(controller.completedSize() == 1,
                "natural exit must retain one completed endpoint");
        controller.cleanupOwner(owner);

        check(child.cleanupCount == 1 && child.terminated,
                "owner death must clean the retained completed endpoint");
        check(controller.completedSize() == 0,
                "owner death must release completed endpoint ownership");
    }

    private static void completedEndpointCanBeDestroyed() {
        OwnedChildController controller = new OwnedChildController();
        FakeChild child = new FakeChild();
        check(controller.register(controller.newOwner(), child), "completed child registration");
        check(controller.processExited(child), "completed child exit");
        check(controller.destroyChild(child), "destroy must find a completed endpoint");
        check(child.cleanupCount == 1, "completed endpoint destroy must clean exactly once");
        check(controller.completedSize() == 0, "destroy must remove completed ownership");
    }

    private static void completedEndpointRetentionIsBounded() {
        OwnedChildController controller = new OwnedChildController();
        OwnedChildController.OwnerToken owner = controller.newOwner();
        FakeChild first = null;
        for (int index = 0; index <= OwnedChildController.MAX_COMPLETED_ENDPOINTS_PER_OWNER;
                index++) {
            FakeChild child = new FakeChild();
            if (first == null) first = child;
            check(controller.register(owner, child), "bounded completed child registration");
            check(controller.processExited(child), "bounded completed child exit");
        }
        check(first.cleanupCount == 1 && !first.terminated,
                "oldest completed endpoint must be closed without terminating an exited process");
        check(controller.completedSize()
                        == OwnedChildController.MAX_COMPLETED_ENDPOINTS_PER_OWNER,
                "completed endpoint retention exceeded the per-owner bound");
    }

    private static void cleanupAllIsIdempotent() {
        OwnedChildController controller = new OwnedChildController();
        FakeChild first = new FakeChild();
        FakeChild second = new FakeChild();
        check(controller.register(controller.newOwner(), first), "first child registration");
        check(controller.register(controller.newOwner(), second), "second child registration");

        controller.cleanupAll();
        controller.cleanupAll();

        check(first.cleanupCount == 1 && first.terminated,
                "cleanupAll must terminate the first child once");
        check(second.cleanupCount == 1 && second.terminated,
                "cleanupAll must terminate the second child once");
        check(controller.size() == 0, "cleanupAll must empty the registry");
    }
}
