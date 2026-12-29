package io.github.libreluoka.server;

import java.io.File;

public final class GrantSourceTest {
    public static void main(String[] args) {
        File defaultPath = new File("/tmp/default-grants.txt");
        assertEquals(defaultPath, GrantSource.select(defaultPath, null));
        assertEquals(new File("/tmp/custom-grants.txt"),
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
