package io.github.libreluoka.server;

final class ClientGrantState {
    private volatile boolean sessionAllowed;

    boolean allows(boolean durableAllowed) {
        return sessionAllowed || durableAllowed;
    }

    boolean isSessionAllowed() {
        return sessionAllowed;
    }

    void allowForSession() {
        sessionAllowed = true;
    }

    void clearSession() {
        sessionAllowed = false;
    }
}
