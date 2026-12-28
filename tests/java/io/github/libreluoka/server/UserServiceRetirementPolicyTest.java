package io.github.libreluoka.server;

public final class UserServiceRetirementPolicyTest {
    public static void main(String[] args) {
        check(UserServiceRetirementPolicy.processAction(
                        UserServiceController.RetirementReason.REMOVED, true)
                        == UserServiceRetirementPolicy.ProcessAction.TERMINATE_AFTER_CLEANUP,
                "normal remove must allow cleanup but bound a stuck destroy callback");
        check(UserServiceRetirementPolicy.processAction(
                        UserServiceController.RetirementReason.LAST_CONNECTION_DIED, true)
                        == UserServiceRetirementPolicy.ProcessAction.TERMINATE_AFTER_CLEANUP,
                "a dead client must not leave a stuck service running indefinitely");
        check(UserServiceRetirementPolicy.NORMAL_EXIT_GRACE_MS > 3000,
                "ordinary teardown must allow the slow cleanup fixture to finish");
        check(UserServiceRetirementPolicy.processAction(
                        UserServiceController.RetirementReason.OWNER_REVOKED, true)
                        == UserServiceRetirementPolicy.ProcessAction.TERMINATE_AFTER_GRACE,
                "revocation must retain forced cleanup");
        check(UserServiceRetirementPolicy.processAction(
                        UserServiceController.RetirementReason.SHUTDOWN, true)
                        == UserServiceRetirementPolicy.ProcessAction.TERMINATE_AFTER_GRACE,
                "server shutdown must retain forced cleanup");
        check(UserServiceRetirementPolicy.processAction(
                        UserServiceController.RetirementReason.REMOVED, false)
                        == UserServiceRetirementPolicy.ProcessAction.TERMINATE_NOW,
                "failed destroy delivery must not orphan the process");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
