package io.github.libreluoka.naruru;

final class ManagerProtocol {
    static final int TRANSACTION = 112;
    static final int VERSION = 1;
    static final String BACKEND = "libreluoka.manager";
    static final int REQUIRED_CAPABILITIES = 1 | 2 | 4 | 8;

    static void validate(String backend, int version, int capabilities) {
        if (!BACKEND.equals(backend)) {
            throw new IllegalArgumentException("Connected Binder is not a LibreLuoka manager backend");
        }
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported manager protocol version: " + version);
        }
        if ((capabilities & REQUIRED_CAPABILITIES) != REQUIRED_CAPABILITIES) {
            throw new IllegalArgumentException("Backend lacks required manager capabilities");
        }
    }

    private ManagerProtocol() {}
}
