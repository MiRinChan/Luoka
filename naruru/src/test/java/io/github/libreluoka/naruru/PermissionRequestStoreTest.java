package io.github.libreluoka.naruru;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import static org.junit.Assert.*;

public class PermissionRequestStoreTest {
    private static final String TOKEN = "server-issued-token";
    @Test public void expiredRequestsAreRemovedBeforeReuse() {
        long[] now = {1000};
        PermissionRequestStore store = new PermissionRequestStore(() -> now[0]);
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        now[0] += 5 * 60 * 1000 + 1;
        assertNull(store.peek());
        assertNull(store.findPresentation(request.presentationId, request.presentationNonce));
        assertEquals(0, store.size());
    }

    @Test public void twoRequestsDoNotOverwriteEachOther() {
        PermissionRequestStore store = new PermissionRequestStore();
        store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        store.enqueue(0, 10001, 2, 7, 0, "a", "d", "second-token");
        assertEquals(2, store.size());
    }

    @Test public void duplicateIdentityIsIdempotent() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest first = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        assertSame(first, store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN));
    }

    @Test public void withdrawingAClientAdvancesOnlyToALivePresentation() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest first = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        PermissionRequest next = store.enqueue(0, 10002, 2, 7, 0, "b", "e", "next");
        int[] signals = {0, 0};
        first.setServerLauncher(() -> signals[0]++);
        next.setServerLauncher(() -> signals[1]++);
        PermissionRequest advanced = store.withdraw(first);
        assertSame(next, advanced);
        assertTrue(first.launchFromServer());
        assertTrue(advanced.launchFromServer());
        assertEquals(0, signals[0]);
        assertEquals(1, signals[1]);
        assertSame(next, store.peek());
        assertNull(store.withdraw(first));
        assertNull(store.withdraw(next));
        assertTrue(next.launchFromServer());
        assertEquals(1, signals[1]);
    }

    @Test public void staleNonceCannotRemoveRequest() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        assertFalse(store.removePresentation(request.presentationId, "stale"));
        assertEquals(1, store.size());
    }

    @Test public void dialogAndNotificationCannotResolveTheSameRequestTogether() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);

        long dialogAttempt = request.tryBeginResolution(true, true);
        long notificationAttempt = request.tryBeginResolution(false, false);

        assertTrue(dialogAttempt > 0);
        assertEquals(PermissionRequest.NO_RESOLUTION_ATTEMPT, notificationAttempt);
        PermissionRequest.ResolutionSnapshot snapshot = request.resolutionSnapshot();
        assertEquals(PermissionRequest.ResolutionState.RESOLVING, snapshot.state);
        assertTrue(snapshot.allowed);
        assertTrue(snapshot.oneTime);
    }

    @Test public void failedResolutionCanRetryTheSameDecision() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        long firstAttempt = request.tryBeginResolution(false, false);

        assertTrue(request.failResolution(firstAttempt, "server unavailable"));
        PermissionRequest.ResolutionSnapshot failed = request.resolutionSnapshot();
        assertEquals(PermissionRequest.ResolutionState.ERROR, failed.state);
        assertEquals("server unavailable", failed.error);
        assertFalse(failed.allowed);

        long retryAttempt = request.retryResolution();
        assertTrue(retryAttempt > firstAttempt);
        assertEquals(PermissionRequest.ResolutionState.RESOLVING,
                request.resolutionSnapshot().state);
    }

    @Test public void cancellationOnServerDeathRejectsLateDecision() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest old = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        long attempt = old.tryBeginResolution(true, false);
        for (PermissionRequest request : store.removeAll()) request.cancel();
        PermissionRequest next = store.enqueue(0, 10001, 1, 7, 0, "a", "d", "new-token");

        assertFalse(old.completeResolution(attempt));
        assertEquals(PermissionRequest.ResolutionState.CANCELED, old.resolutionSnapshot().state);
        assertEquals(PermissionRequest.NO_RESOLUTION_ATTEMPT, old.tryBeginResolution(true, false));
        assertSame(next, store.peek());
    }

    @Test public void staleCallbackCannotOverwriteAReplacementAttempt() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        long firstAttempt = request.tryBeginResolution(true, false);
        assertTrue(request.failResolution(firstAttempt, "temporary failure"));
        long retryAttempt = request.retryResolution();

        assertFalse(request.failResolution(firstAttempt, "late failure"));
        assertFalse(request.completeResolution(firstAttempt));
        assertEquals(PermissionRequest.ResolutionState.RESOLVING,
                request.resolutionSnapshot().state);
        assertTrue(request.completeResolution(retryAttempt));
        assertEquals(PermissionRequest.ResolutionState.RESOLVED,
                request.resolutionSnapshot().state);
    }

    @Test public void withdrawingDeadRequesterAdvancesQueueAndRejectsDelayedLaunch() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest old = store.enqueue(0, 10001, 10, 1, 0, "a", "d", TOKEN);
        PermissionRequest next = store.enqueue(0, 10001, 12, 1, 0, "a", "d", "new-token");
        long attempt = old.tryBeginResolution(true, false);

        assertSame(next, store.withdraw(old));
        assertEquals(PermissionRequest.ResolutionState.CANCELED, old.resolutionSnapshot().state);
        assertFalse(old.completeResolution(attempt));
        assertNull(store.withdraw(old));
        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10001, 10, 1, 0, "a", "d", TOKEN, old.presentationId, old.presentationNonce));
        assertSame(next, store.peek());
        assertEquals(PermissionRequest.ResolutionState.PROMPT, next.resolutionSnapshot().state);
    }

    @Test public void withdrawingQueuedRequesterCannotRelaunchOrCancelOtherPrompts() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest first = store.enqueue(0, 10001, 10, 1, 0, "a", "d", TOKEN);
        PermissionRequest queued = store.enqueue(0, 10002, 20, 2, 0, "b", "e", "other");

        assertNull(store.withdraw(queued));
        PermissionRequest replacement = store.enqueue(0, 10002, 20, 2, 0, "b", "e", "other");
        assertNull(store.withdraw(queued));
        assertSame(first, store.peek());
        assertSame(replacement, store.withdraw(first));
        assertSame(replacement, store.peek());
    }

    @Test public void successfulResolutionCanBeRemovedOnlyByExactPresentation() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        long attempt = request.tryBeginResolution(true, false);

        assertTrue(request.completeResolution(attempt));
        assertEquals(PermissionRequest.NO_RESOLUTION_ATTEMPT,
                request.tryBeginResolution(false, false));
        assertFalse(store.removePresentation(request.presentationId, "stale"));
        assertTrue(store.removePresentation(
                request.presentationId, request.presentationNonce));
        assertNull(store.findPresentation(
                request.presentationId, request.presentationNonce));
    }

    @Test public void everyVisibleDialogObservesCurrentAndFutureState() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest request = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        AtomicInteger oldDialogUpdates = new AtomicInteger();
        AtomicInteger secondDialogUpdates = new AtomicInteger();
        PermissionRequest.ResolutionListener oldDialog = oldDialogUpdates::incrementAndGet;
        PermissionRequest.ResolutionListener secondDialog =
                secondDialogUpdates::incrementAndGet;

        request.addResolutionListener(oldDialog);
        long attempt = request.tryBeginResolution(true, false);
        request.addResolutionListener(secondDialog);
        assertTrue(request.failResolution(attempt, "failed"));

        assertEquals(3, oldDialogUpdates.get());
        assertEquals(2, secondDialogUpdates.get());
        request.removeResolutionListener(oldDialog);
        long retryAttempt = request.retryResolution();
        assertTrue(request.completeResolution(retryAttempt));
        assertEquals(3, oldDialogUpdates.get());
        assertEquals(4, secondDialogUpdates.get());
    }

    @Test public void completingTheOldestRequestReturnsTheNextRequest() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest first = store.enqueue(0, 10001, 1, 7, 0, "a", "d", TOKEN);
        PermissionRequest second = store.enqueue(0, 10002, 2, 8, 0, "b", "e", "second-token");

        assertNull(store.removePresentationAndPeek(first.presentationId, "stale"));
        assertSame(first, store.peek());
        assertSame(second, store.removePresentationAndPeek(
                first.presentationId, first.presentationNonce));
        assertSame(second, store.peek());
        assertNull(store.removePresentationAndPeek(
                second.presentationId, second.presentationNonce));
        assertNull(store.peek());
    }

    @Test public void immutablePresentationCanBeRestoredAfterProcessRecreation() {
        PermissionRequestStore restoredStore = new PermissionRequestStore();

        PermissionRequest restored = restoredStore.restore(
                10, 1010001, 321, 7, 1, "restored.app", "sha256:abcd", TOKEN,
                42, "notification-nonce");

        assertEquals(10, restored.userId);
        assertEquals(1010001, restored.uid);
        assertEquals(321, restored.pid);
        assertEquals(7, restored.requestCode);
        assertEquals(1, restored.serverMode);
        assertEquals("restored.app", restored.packageName);
        assertEquals("sha256:abcd", restored.signingDigest);
        assertEquals(TOKEN, restored.requestToken);
        assertEquals(42, restored.presentationId);
        assertEquals("notification-nonce", restored.presentationNonce);
        assertSame(restored, restoredStore.findPresentation(42, "notification-nonce"));

        PermissionRequest next = restoredStore.enqueue(
                0, 10002, 55, 8, 0, "next.app", "sha256:ef01", "next-token");
        assertTrue(next.presentationId > restored.presentationId);
    }

    @Test public void restoreRejectsChangedPayloadForTheSameRequestIdentity() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest restored = store.restore(
                0, 10001, 1, 7, 0, "a", "digest", TOKEN, 9, "nonce");
        assertSame(restored, store.restore(
                0, 10001, 1, 7, 0, "a", "digest", TOKEN, 9, "nonce"));

        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10001, 1, 7, 0, "different", "digest", TOKEN, 9, "nonce"));
        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10001, 1, 7, 0, "a", "digest", TOKEN, 10, "other-nonce"));
        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10002, 2, 8, 0, "b", "other-digest", "other-token", 9, "nonce"));
        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10001, 1, 7, 0, "a", "digest", TOKEN, -1, "nonce"));
        assertThrows(IllegalArgumentException.class, () -> store.restore(
                0, 10001, 1, 7, 0, "a", "digest", TOKEN, 9, ""));
    }

    @Test public void samePidRequestCodeWithNewTokenCreatesANewRequest() {
        PermissionRequestStore store = new PermissionRequestStore();
        PermissionRequest oldRequest = store.enqueue(0, 10001, 123, 7, 0,
                "a", "digest", "old-token");
        PermissionRequest newRequest = store.enqueue(0, 10001, 123, 7, 0,
                "a", "digest", "new-token");

        assertNotSame(oldRequest, newRequest);
        assertEquals(2, store.size());
    }
}
