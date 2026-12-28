package io.github.libreluoka.server;

public final class ServerModeTest {
    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertThrows(Class<? extends Throwable> type, Runnable action) {
        try {
            action.run();
        } catch (Throwable error) {
            if (type.isInstance(error)) return;
            throw new AssertionError("unexpected exception: " + error, error);
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    public static void main(String[] args) {
        assertEquals(GrantRecord.MODE_ROOT, ServerMode.fromUid(ServerMode.ROOT_UID));
        assertEquals(GrantRecord.MODE_SHELL, ServerMode.fromUid(ServerMode.SHELL_UID));
        assertEquals("root", ServerMode.nameOf(GrantRecord.MODE_ROOT));
        assertEquals("shell", ServerMode.nameOf(GrantRecord.MODE_SHELL));
        assertThrows(SecurityException.class, () -> ServerMode.fromUid(1000));
        assertThrows(SecurityException.class, () -> ServerMode.fromUid(10000));
        assertThrows(IllegalArgumentException.class, () -> ServerMode.nameOf(-1));
        System.out.println("ServerModeTest passed");
    }
}
