package io.github.libreluoka.server;

import java.io.IOException;
import java.util.List;

final class DurableGrantController {
    interface RuntimeSnapshot {
        void replaceForUidMode(int userId, int uid, int serverMode,
                List<GrantRecord> replacements);

        void updateExact(GrantRecord replacement);

        void removePackage(int userId, int uid, String packageName);
    }

    private final GrantPersistence persistence;
    private final RuntimeSnapshot runtime;

    DurableGrantController(GrantPersistence persistence, RuntimeSnapshot runtime) {
        this.persistence = persistence;
        this.runtime = runtime;
    }

    synchronized void replaceForUidMode(int userId, int uid, int serverMode,
            List<GrantRecord> replacements) throws IOException {
        GrantStore.validateReplaceForUidMode(userId, uid, serverMode, replacements);
        persistence.replaceForUidMode(userId, uid, serverMode, replacements);
        runtime.replaceForUidMode(userId, uid, serverMode, replacements);
    }

    synchronized void removePackage(int userId, int uid, String packageName)
            throws IOException {
        persistence.removePackage(userId, uid, packageName);
        runtime.removePackage(userId, uid, packageName);
    }

    synchronized void replaceExact(GrantRecord replacement) throws IOException {
        GrantStore.validateExact(replacement);
        persistence.replaceExact(replacement);
        runtime.updateExact(replacement);
    }
}
