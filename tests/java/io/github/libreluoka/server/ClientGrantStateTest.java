package io.github.libreluoka.server;

public final class ClientGrantStateTest {
    public static void main(String[] args) {
        ClientGrantState state = new ClientGrantState();
        assertFalse(state.allows(false));

        state.allowForSession();
        assertTrue(state.allows(false));
        assertTrue(state.allows(false));

        state.clearSession();
        assertFalse(state.allows(false));
        assertTrue(state.allows(true));

        ClientGrantState restarted = new ClientGrantState();
        assertFalse(restarted.allows(false));
        System.out.println("all client grant state tests passed");
    }

    private static void assertTrue(boolean value) {
        if (!value) throw new AssertionError("expected true");
    }

    private static void assertFalse(boolean value) {
        if (value) throw new AssertionError("expected false");
    }
}
