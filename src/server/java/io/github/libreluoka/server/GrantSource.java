package io.github.libreluoka.server;

import java.nio.file.Path;

final class GrantSource {
    private GrantSource() {
    }

    static Path select(Path defaultPath, String configuredPath) {
        if (configuredPath == null) return defaultPath;
        if (configuredPath.isEmpty()) {
            throw new IllegalArgumentException("grant path must not be empty");
        }
        return Path.of(configuredPath);
    }
}
