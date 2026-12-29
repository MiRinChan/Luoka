package io.github.libreluoka.naruru;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CompatIoTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void base64MatchesJdkEncoderAcrossLengthsAndWrapping() {
        Random random = new Random(42L);
        for (int len : new int[] {0, 1, 2, 3, 4, 47, 48, 49, 100, 1024}) {
            byte[] data = new byte[len];
            random.nextBytes(data);
            assertEquals(
                    Base64.getEncoder().encodeToString(data),
                    CompatIo.encodeBase64(data, 0));
            assertEquals(
                    Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(data),
                    CompatIo.encodeBase64(data, 64));
        }
    }

    @Test
    public void atomicWriteAndReadRoundTripWithOwnerPermissions() throws Exception {
        File dir = temporary.newFolder();
        File target = new File(dir, "secret.bin");
        byte[] first = "first-secret".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second-secret-longer".getBytes(StandardCharsets.UTF_8);

        CompatIo.writeAtomically(target, first, true);
        assertArrayEquals(first, CompatIo.readAllBytes(target));

        CompatIo.writeAtomically(target, second, true);
        assertArrayEquals(second, CompatIo.readAllBytes(target));
        assertEquals(1, dir.list().length);

        CompatIo.deleteIfExists(target);
        assertFalse(target.exists());
        CompatIo.deleteIfExists(target);
    }

    @Test
    public void symlinkDetectionHandlesRegularSymlinkAndDanglingLink() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path regular = Files.write(root.resolve("real"), new byte[] {1});
        Path link = Files.createSymbolicLink(root.resolve("link"), regular);
        Path dangling = Files.createSymbolicLink(root.resolve("dangling"), root.resolve("missing"));

        assertFalse(CompatIo.isSymbolicLink(regular.toFile()));
        assertTrue(CompatIo.isSymbolicLink(link.toFile()));
        assertTrue(CompatIo.isSymbolicLink(dangling.toFile()));
    }

    @Test
    public void joinLinesMatchesExpectedOutput() {
        assertEquals("", CompatIo.joinLines(null));
        assertEquals("", CompatIo.joinLines(Collections.emptyList()));
        assertEquals("only", CompatIo.joinLines(Collections.singletonList("only")));
        assertEquals("a\nb\nc", CompatIo.joinLines(Arrays.asList("a", "b", "c")));
    }
}
