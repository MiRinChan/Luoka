package io.github.libreluoka.naruru;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;

final class RootStartupFiles {
    // A previous process's root command can survive its manager for up to 25 seconds.
    static final long RETENTION_MILLIS = 120_000;
    private static final String PREFIX = "root-start-";
    private static final SecureRandom RANDOM = new SecureRandom();

    static File create(File files, long now) throws IOException {
        if (files == null || !files.isDirectory()) {
            throw new IOException("Startup files directory unavailable");
        }
        File[] entries = files.listFiles();
        if (entries != null) {
            for (File entry : entries) {
                if (!entry.getName().startsWith(PREFIX)) continue;
                long modified = entry.lastModified();
                if (now >= modified && now - modified >= RETENTION_MILLIS) {
                    remove(entry);
                }
            }
        }
        for (int attempt = 0; attempt < 16; attempt++) {
            long suffix = RANDOM.nextLong() & Long.MAX_VALUE;
            File directory = new File(files, PREFIX + Long.toHexString(suffix));
            if (directory.mkdir()) return directory;
        }
        throw new IOException("Cannot create root startup staging directory");
    }

    static void remove(File path) throws IOException {
        if (path == null || (!path.exists() && !CompatIo.isSymbolicLink(path))) return;
        // Remove symlinks themselves without traversing into their targets.
        if (path.isDirectory() && !CompatIo.isSymbolicLink(path)) {
            File[] children = path.listFiles();
            if (children == null) {
                throw new IOException("Cannot list directory: " + path.getAbsolutePath());
            }
            for (File child : children) {
                remove(child);
            }
        }
        if (!path.delete() && (path.exists() || CompatIo.isSymbolicLink(path))) {
            throw new IOException("Cannot remove: " + path.getAbsolutePath());
        }
    }

    private RootStartupFiles() {}
}
