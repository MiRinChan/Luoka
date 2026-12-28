package io.github.libreluoka.naruru;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RootStartupFilesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void stalePartialCopyIsReclaimedAndOtherFilesRemain() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path stale = Files.createDirectory(root.resolve("root-start-interrupted"));
        Path partial = Files.write(stale.resolve("partial.dex"), new byte[]{1});
        assertTrue(partial.toFile().setReadOnly());
        Path unrelated = Files.write(root.resolve("user-data"), new byte[]{2});
        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(stale, FileTime.fromMillis(now - RootStartupFiles.RETENTION_MILLIS));
        Path created = RootStartupFiles.create(root, now);
        assertFalse(Files.exists(stale));
        assertTrue(Files.isDirectory(created));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(unrelated));
        RootStartupFiles.remove(created);
        assertFalse(Files.exists(created));
    }

    @Test public void recentAndFutureDirectoriesArePreserved() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path recent = Files.createDirectory(root.resolve("root-start-recent"));
        Path future = Files.createDirectory(root.resolve("root-start-future"));
        long now = System.currentTimeMillis();
        Files.setLastModifiedTime(recent, FileTime.fromMillis(now - RootStartupFiles.RETENTION_MILLIS + 1));
        Files.setLastModifiedTime(future, FileTime.fromMillis(now + 10_000));
        RootStartupFiles.remove(RootStartupFiles.create(root, now));
        assertTrue(Files.exists(recent));
        assertTrue(Files.exists(future));
    }

    @Test public void cleanupDoesNotFollowLinksOutsideStaging() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path outside = temporary.newFolder().toPath();
        Path protectedFile = Files.write(outside.resolve("keep"), new byte[]{3});
        Path staging = RootStartupFiles.create(root, System.currentTimeMillis());
        Files.createSymbolicLink(staging.resolve("outside"), outside);
        RootStartupFiles.remove(staging);
        assertFalse(Files.exists(staging));
        assertArrayEquals(new byte[]{3}, Files.readAllBytes(protectedFile));
    }
}
