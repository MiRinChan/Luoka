package io.github.libreluoka.naruru;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import io.github.libreluoka.naruru.scripts.ScriptBus;
import org.junit.Test;

public class RishBridgeTest {
    @Test public void disabledComponentsDoNotQueryShizuku() {
        assertFalse(ScriptBus.isRishEnabled());
        assertNull(RishProvider.binderResult(RishProvider.METHOD_GET_BINDER));
        assertNull(RishBinderReceiver.liveBinder());
    }
}
