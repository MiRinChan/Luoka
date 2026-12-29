package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GrantDecisionStateTest {
    private static final int UID = 10_123;

    @Test
    public void latestTapSupersedesQueuedAndInFlightDecisions() {
        GrantDecisionState state = new GrantDecisionState();
        GrantDecisionState.Attempt first = state.begin(UID, GrantDecisionState.VALUE_ALLOWED);
        GrantDecisionState.Attempt second = state.begin(UID, GrantDecisionState.VALUE_DENIED);
        GrantDecisionState.Attempt last = state.begin(UID, GrantDecisionState.VALUE_ALLOWED);
        assertFalse(state.isPending(first));
        assertFalse(state.isPending(second));
        assertTrue(state.isPending(last));
        assertFalse(state.complete(first, true));
        assertFalse(state.complete(second, false));
        assertTrue(state.complete(last, true));

        // A successful write may still be waiting for the next server scan.
        GrantDecisionState.Attempt reverse = state.begin(UID, GrantDecisionState.VALUE_DENIED);
        state.reconcile(UID, GrantDecisionState.VALUE_ALLOWED);
        assertTrue(state.isPending(reverse));
        assertEquals(GrantDecisionState.VALUE_DENIED, state.snapshot(UID).value);
        assertTrue(state.complete(reverse, true));
        state.reconcile(UID, GrantDecisionState.VALUE_DENIED);
        assertEquals(GrantDecisionState.STATUS_IDLE, state.snapshot(UID).status);
    }

    @Test
    public void completionPublishesSuccessOrError() {
        GrantDecisionState state = new GrantDecisionState();
        GrantDecisionState.Attempt allowed =
                state.begin(UID, GrantDecisionState.VALUE_ALLOWED);
        assertNotNull(allowed);

        assertTrue(state.complete(allowed, true));
        assertEquals(GrantDecisionState.STATUS_SUCCESS, state.snapshot(UID).status);

        state.clear();
        GrantDecisionState.Attempt denied =
                state.begin(UID, GrantDecisionState.VALUE_DENIED);
        assertNotNull(denied);
        assertTrue(state.complete(denied, false));
        assertEquals(GrantDecisionState.STATUS_ERROR, state.snapshot(UID).status);
    }

    @Test
    public void staleCompletionCannotOverwriteRetry() {
        GrantDecisionState state = new GrantDecisionState();
        GrantDecisionState.Attempt first =
                state.begin(UID, GrantDecisionState.VALUE_ALLOWED);
        assertNotNull(first);
        assertTrue(state.complete(first, false));

        GrantDecisionState.Attempt retry =
                state.begin(UID, GrantDecisionState.VALUE_DENIED);
        assertNotNull(retry);
        assertEquals(GrantDecisionState.STATUS_PENDING, state.snapshot(UID).status);

        assertFalse(state.complete(first, true));
        GrantDecisionState.Snapshot snapshot = state.snapshot(UID);
        assertEquals(GrantDecisionState.STATUS_PENDING, snapshot.status);
        assertEquals(GrantDecisionState.VALUE_DENIED, snapshot.value);
    }

    @Test
    public void authoritativeSnapshotClearsMatchingSuccess() {
        GrantDecisionState state = new GrantDecisionState();
        GrantDecisionState.Attempt attempt =
                state.begin(UID, GrantDecisionState.VALUE_ALLOWED);
        assertNotNull(attempt);
        assertTrue(state.complete(attempt, true));

        state.reconcile(UID, GrantDecisionState.VALUE_DENIED);
        assertEquals(GrantDecisionState.STATUS_SUCCESS, state.snapshot(UID).status);

        state.reconcile(UID, GrantDecisionState.VALUE_ALLOWED);
        assertEquals(GrantDecisionState.STATUS_IDLE, state.snapshot(UID).status);
    }

    @Test
    public void exactIdentityCanBeAllowedDeniedAndAllowedAgain() {
        GrantDecisionState state = new GrantDecisionState();
        String identityKey = "10\u0000" + UID
                + "\u0000example.client\u0000digest-a\u00001";

        GrantDecisionState.Attempt allow =
                state.begin(identityKey, UID, GrantDecisionState.VALUE_ALLOWED);
        assertNotNull(allow);
        assertTrue(state.complete(allow, true));
        state.reconcile(identityKey, GrantDecisionState.VALUE_ALLOWED);
        assertEquals(GrantDecisionState.STATUS_IDLE, state.snapshot(identityKey).status);

        GrantDecisionState.Attempt deny =
                state.begin(identityKey, UID, GrantDecisionState.VALUE_DENIED);
        assertNotNull(deny);
        assertTrue(state.complete(deny, true));
        state.reconcile(identityKey, GrantDecisionState.VALUE_DENIED);
        assertEquals(GrantDecisionState.STATUS_IDLE, state.snapshot(identityKey).status);

        GrantDecisionState.Attempt allowAgain =
                state.begin(identityKey, UID, GrantDecisionState.VALUE_ALLOWED);
        assertNotNull(allowAgain);
    }

    @Test
    public void exactIdentityReconcileDoesNotClearAnotherUserSignatureOrMode() {
        GrantDecisionState state = new GrantDecisionState();
        String first = "0\u0000" + UID
                + "\u0000example.client\u0000digest-a\u00001";
        String otherUser = "10\u0000" + UID
                + "\u0000example.client\u0000digest-a\u00001";
        String otherSignature = "0\u0000" + UID
                + "\u0000example.client\u0000digest-b\u00001";
        String otherMode = "0\u0000" + UID
                + "\u0000example.client\u0000digest-a\u00002";

        for (String key : new String[] {first, otherUser, otherSignature, otherMode}) {
            GrantDecisionState.Attempt attempt =
                    state.begin(key, UID, GrantDecisionState.VALUE_ALLOWED);
            assertNotNull(attempt);
            assertTrue(state.complete(attempt, true));
        }

        state.reconcile(first, GrantDecisionState.VALUE_ALLOWED);

        assertEquals(GrantDecisionState.STATUS_IDLE, state.snapshot(first).status);
        assertEquals(GrantDecisionState.STATUS_SUCCESS, state.snapshot(otherUser).status);
        assertEquals(GrantDecisionState.STATUS_SUCCESS, state.snapshot(otherSignature).status);
        assertEquals(GrantDecisionState.STATUS_SUCCESS, state.snapshot(otherMode).status);
    }
}
