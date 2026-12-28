package io.github.libreluoka.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** The fixed deployment targets in start.sh. No caller-supplied file names. */
final class DeploymentFiles {
    private DeploymentFiles() {}

    static boolean remove(Path directory) {
        boolean complete = true;
        for (String name : new String[] {
                "libreluoka_hybrid.dex", "liblibreluoka_server_jni.so", "libreluoka_process_launcher"
        }) {
            Path file = directory.resolve(name);
            try {
                if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    complete = false;
                    continue;
                }
                Files.deleteIfExists(file);
            } catch (IOException | SecurityException error) {
                complete = false;
            }
        }
        return complete;
    }
}
