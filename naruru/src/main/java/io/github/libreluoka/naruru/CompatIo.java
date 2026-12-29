package io.github.libreluoka.naruru;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * API 24-safe file I/O, symlink detection, line joining, and Base64 helpers
 * without requiring {@code java.nio.file} or {@code java.util.Base64}.
 */
public final class CompatIo {
    private static final char[] BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private CompatIo() {}

    public static byte[] readAllBytes(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }

    public static void writeBytes(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create directory: " + parent.getAbsolutePath());
        }
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    public static void writeAtomically(File target, byte[] bytes, boolean ownerOnly)
            throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create directory: " + parent.getAbsolutePath());
        }
        File temp = File.createTempFile(target.getName() + ".", ".tmp", parent);
        boolean moved = false;
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.flush();
                out.getFD().sync();
            }
            if (ownerOnly) {
                temp.setReadable(false, false);
                temp.setWritable(false, false);
                if (!temp.setReadable(true, true) || !temp.setWritable(true, true)) {
                    throw new IOException("Cannot restrict file permissions: " + target.getName());
                }
            }
            if (!temp.renameTo(target)) {
                throw new IOException("Cannot atomically replace: " + target.getName());
            }
            moved = true;
        } finally {
            if (!moved) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }
    }

    public static void replaceFile(File temp, File target) throws IOException {
        if (!temp.renameTo(target)) {
            throw new IOException("Cannot replace file: " + target.getAbsolutePath());
        }
    }

    public static void deleteIfExists(File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("Cannot delete file: " + file.getAbsolutePath());
        }
    }

    /**
     * Checks whether {@code file} itself is a symbolic link (even if dangling).
     * Fails closed by returning {@code true} if canonicalization throws an {@link IOException}.
     */
    public static boolean isSymbolicLink(File file) {
        try {
            return OsConstants.S_ISLNK(Os.lstat(file.getAbsolutePath()).st_mode);
        } catch (ErrnoException error) {
            return false;
        } catch (RuntimeException | LinkageError unavailableOnHostJvm) {
            // Host JVM unit tests stub android.system.Os; fall back to POSIX path checks.
            try {
                File parent = file.getParentFile();
                File candidate = parent == null
                        ? file
                        : new File(parent.getCanonicalFile(), file.getName());
                if (!candidate.getCanonicalPath().equals(candidate.getPath())) {
                    return true;
                }
                if (parent != null && !file.exists()) {
                    String[] names = parent.list();
                    if (names != null) {
                        String targetName = file.getName();
                        for (String name : names) {
                            if (targetName.equals(name)) return true;
                        }
                    }
                }
                return false;
            } catch (IOException error) {
                return true;
            }
        }
    }

    public static String joinLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append('\n');
            out.append(lines.get(i));
        }
        return out.toString();
    }

    /**
     * RFC 4648 standard Base64 encoder usable on API 24+ and host JVM unit tests alike.
     * Pass {@code lineLength <= 0} for single-line output or {@code 64} for PEM-wrapped output.
     */
    public static String encodeBase64(byte[] bytes, int lineLength) {
        if (bytes.length == 0) return "";
        int encodedLen = ((bytes.length + 2) / 3) * 4;
        int extraNewlines = lineLength > 0 ? Math.max(0, (encodedLen - 1) / lineLength) : 0;
        StringBuilder out = new StringBuilder(encodedLen + extraNewlines);
        int column = 0;
        for (int i = 0; i < bytes.length; i += 3) {
            int b0 = bytes[i] & 0xff;
            int remaining = bytes.length - i;
            int b1 = remaining > 1 ? bytes[i + 1] & 0xff : 0;
            int b2 = remaining > 2 ? bytes[i + 2] & 0xff : 0;
            int triple = (b0 << 16) | (b1 << 8) | b2;
            char[] quad = {
                    BASE64_ALPHABET[(triple >>> 18) & 0x3f],
                    BASE64_ALPHABET[(triple >>> 12) & 0x3f],
                    remaining > 1 ? BASE64_ALPHABET[(triple >>> 6) & 0x3f] : '=',
                    remaining > 2 ? BASE64_ALPHABET[triple & 0x3f] : '=',
            };
            for (char ch : quad) {
                if (lineLength > 0 && column == lineLength) {
                    out.append('\n');
                    column = 0;
                }
                out.append(ch);
                column++;
            }
        }
        return out.toString();
    }
}
