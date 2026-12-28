package io.github.libreluoka.server;

final class UserServiceRetirementPolicy {
    // Ordinary teardown may flush data asynchronously. A one-way destroy
    // transaction does not guarantee that the service will ever exit.
    static final long NORMAL_EXIT_GRACE_MS = 5000;

    enum ProcessAction {
        TERMINATE_NOW,
        TERMINATE_AFTER_CLEANUP,
        TERMINATE_AFTER_GRACE
    }

    private UserServiceRetirementPolicy() {}

    static ProcessAction processAction(
            UserServiceController.RetirementReason reason, boolean destroyQueued) {
        if (!destroyQueued) return ProcessAction.TERMINATE_NOW;
        return isNormalExit(reason) ? ProcessAction.TERMINATE_AFTER_CLEANUP
                : ProcessAction.TERMINATE_AFTER_GRACE;
    }

    static boolean isNormalExit(UserServiceController.RetirementReason reason) {
        return reason == UserServiceController.RetirementReason.REMOVED
                || reason == UserServiceController.RetirementReason.LAST_CONNECTION_DIED;
    }
}
