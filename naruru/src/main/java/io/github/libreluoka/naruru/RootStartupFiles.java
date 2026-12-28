package io.github.libreluoka.naruru;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;

final class RootStartupFiles {
    // A previous process's root command can survive its manager for up to 25 seconds.
    static final long RETENTION_MILLIS = 120_000;
    private static final String PREFIX = "root-start-";

    static Path create(Path files, long now) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(files, PREFIX + "*")) {
            for (Path entry : entries) {
                long modified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toMillis();
                if (now >= modified && now - modified >= RETENTION_MILLIS) remove(entry);
            }
        }
        return Files.createTempDirectory(files, PREFIX);
    }

    static void remove(Path path) throws IOException {
        // The default tree walk removes symlinks themselves and never visits their targets.
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path directory, IOException error)
                    throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private RootStartupFiles() {}
}
