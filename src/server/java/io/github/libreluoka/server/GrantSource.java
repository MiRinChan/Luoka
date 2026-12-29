package io.github.libreluoka.server;

import java.io.File;

final class GrantSource {
    private GrantSource() {
    }

    static File select(File defaultPath, String configuredPath) {
        if (configuredPath == null) return defaultPath;
        if (configuredPath.isEmpty()) {
            throw new IllegalArgumentException("grant path must not be empty");
        }
        return new File(configuredPath);
    }
}
