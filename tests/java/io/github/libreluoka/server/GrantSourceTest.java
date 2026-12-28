package io.github.libreluoka.server;

import java.nio.file.Path;

public final class GrantSourceTest {
    public static void main(String[] args) {
        Path defaultPath = Path.of("/tmp/default-grants.txt");
        assertEquals(defaultPath, GrantSource.select(defaultPath, null));
        assertEquals(Path.of("/tmp/custom-grants.txt"),
                GrantSource.select(defaultPath, "/tmp/custom-grants.txt"));
        try {
            GrantSource.select(defaultPath, "");
            throw new AssertionError("empty grant path unexpectedly accepted");
        } catch (IllegalArgumentException expected) {
        }
        System.out.println("all grant source tests passed");
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(expected + " != " + actual);
        }
    }
}
