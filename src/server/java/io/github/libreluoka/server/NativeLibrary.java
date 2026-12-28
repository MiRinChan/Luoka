package io.github.libreluoka.server;

final class NativeLibrary {
    private static final String LIBRARY_PATH = "/data/local/tmp/liblibreluoka_server_jni.so";
    private static volatile boolean loaded;

    private NativeLibrary() {}

    static void ensureLoaded() {
        if (loaded) return;
        synchronized (NativeLibrary.class) {
            if (loaded) return;
            System.load(LIBRARY_PATH);
            loaded = true;
        }
    }
}
