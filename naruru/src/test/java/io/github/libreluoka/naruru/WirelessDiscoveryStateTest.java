package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WirelessDiscoveryStateTest {
    @Test
    public void lostServiceCannotReturnThroughLateResolve() {
        WirelessDiscoveryState state = new WirelessDiscoveryState();
        long epoch = state.reset();
        long ticket = state.found(epoch, "device", false);
        state.lost(epoch, "device", false);
        assertFalse(state.resolved(epoch, ticket, "device", "127.0.0.1:37000", false));
        assertEquals("", state.connectEndpoint());
    }

    @Test
    public void rediscoveryRejectsEveryCallbackFromPreviousRound() {
        WirelessDiscoveryState state = new WirelessDiscoveryState();
        long oldEpoch = state.reset();
        long oldTicket = state.found(oldEpoch, "device", true);
        long epoch = state.reset();
        long ticket = state.found(epoch, "device", true);
        assertTrue(state.resolved(epoch, ticket, "device", "127.0.0.1:38000", true));
        assertFalse(state.resolved(oldEpoch, oldTicket, "device", "127.0.0.1:37000", true));
        state.lost(oldEpoch, "device", true);
        assertEquals(0, state.found(oldEpoch, "other", false));
        assertEquals("127.0.0.1:38000", state.pairingEndpoint());
    }

    @Test
    public void changedPortCannotBeOverwrittenByOlderResolve() {
        WirelessDiscoveryState state = new WirelessDiscoveryState();
        long epoch = state.reset();
        long oldTicket = state.found(epoch, "device", false);
        long ticket = state.found(epoch, "device", false);
        assertTrue(state.resolved(epoch, ticket, "device", "127.0.0.1:38000", false));
        assertFalse(state.resolved(epoch, oldTicket, "device", "127.0.0.1:37000", false));
        assertEquals("127.0.0.1:38000", state.connectEndpoint());
    }

    @Test
    public void pairingDropsForeignEndpointAndSelectsMatchingDevice() {
        WirelessDiscoveryState state = new WirelessDiscoveryState();
        long epoch = state.reset();
        long foreign = state.found(epoch, "foreign", false);
        state.resolved(epoch, foreign, "foreign", "127.0.0.1:37000", false);
        state.setPairedGuid("paired");
        assertEquals("", state.connectEndpoint());
        long paired = state.found(epoch, "paired", false);
        state.resolved(epoch, paired, "paired", "127.0.0.1:38000", false);
        assertEquals("paired", state.snapshot()[2]);
        assertEquals("127.0.0.1:38000", state.snapshot()[3]);
        state.lost(epoch, "paired", false);
        assertEquals("", state.connectEndpoint());
        paired = state.found(epoch, "paired", false);
        state.resolved(epoch, paired, "paired", "127.0.0.1:39000", false);
        assertEquals("127.0.0.1:39000", state.connectEndpoint());
    }

    @Test
    public void credentialIdentitySurvivesDiscoveryReset() {
        WirelessDiscoveryState state = new WirelessDiscoveryState();
        state.setPairedGuid("paired");
        long epoch = state.reset();
        long ticket = state.found(epoch, "foreign", false);
        state.resolved(epoch, ticket, "foreign", "127.0.0.1:37000", false);
        assertEquals("", state.connectEndpoint());
    }
}
