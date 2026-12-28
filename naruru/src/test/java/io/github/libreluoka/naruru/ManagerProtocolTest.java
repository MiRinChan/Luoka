package io.github.libreluoka.naruru;

import static org.junit.Assert.assertThrows;
import org.junit.Test;

public class ManagerProtocolTest {
    @Test public void compatibleBackendAllowsAdditionalCapabilities() {
        ManagerProtocol.validate(ManagerProtocol.BACKEND, 1, 15);
        ManagerProtocol.validate(ManagerProtocol.BACKEND, 1, 31);
    }

    @Test public void unrelatedAndMissingBackendMarkersAreRejected() {
        for (String backend : new String[] {null, "", "other.manager"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ManagerProtocol.validate(backend, 1, 15));
        }
    }

    @Test public void incompatibleMajorAndMissingFeaturesAreRejected() {
        for (int version : new int[] {-1, 0, 2}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ManagerProtocol.validate(ManagerProtocol.BACKEND, version, 15));
        }
        for (int capabilities : new int[] {0, 3, 7, 11, 13, 14}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ManagerProtocol.validate(ManagerProtocol.BACKEND, 1, capabilities));
        }
    }
}
