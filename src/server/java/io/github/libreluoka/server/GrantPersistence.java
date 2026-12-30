package io.github.libreluoka.server;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;

final class GrantPersistence {
    interface AtomicReplace {
        void replace(File temporary, File target) throws IOException;
    }

    interface DirectorySync {
        void force(File directory) throws IOException;
    }

    static final class LoadResult {
        final List<GrantRecord> records;
        final int discardedOneTimeRecords;
        final int discardedInsecureIdentityRecords;
        final int discardedMalformedRecords;

        LoadResult(List<GrantRecord> records, int discardedOneTimeRecords,
                int discardedInsecureIdentityRecords, int discardedMalformedRecords) {
            this.records = Collections.unmodifiableList(new ArrayList<>(records));
            this.discardedOneTimeRecords = discardedOneTimeRecords;
            this.discardedInsecureIdentityRecords = discardedInsecureIdentityRecords;
            this.discardedMalformedRecords = discardedMalformedRecords;
        }
    }

    private final File path;
    private final AtomicReplace replace;
    private final DirectorySync directorySync;
    private TreeMap<String, GrantRecord> records = new TreeMap<>();

    GrantPersistence(File path) {
        this(path, GrantPersistence::atomicReplaceFile, GrantPersistence::forceDirectory);
    }

    GrantPersistence(File path, AtomicReplace replace) {
        this(path, replace, GrantPersistence::forceDirectory);
    }

    GrantPersistence(File path, AtomicReplace replace, DirectorySync directorySync) {
        this.path = path;
        this.replace = replace;
        this.directorySync = directorySync;
    }

    synchronized LoadResult load(int currentServerMode) throws IOException {
        TreeMap<String, GrantRecord> loaded = new TreeMap<>();
        int discardedOneTime = 0;
        int discardedInsecureIdentity = 0;
        int discardedMalformed = 0;
        if (path.exists()) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
                String original;
                while ((original = reader.readLine()) != null) {
                    String line = original.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    try {
                        GrantRecord record = parse(line, currentServerMode);
                        if (!record.isDurable()) {
                            discardedOneTime++;
                            continue;
                        }
                        if (record.packageName.isEmpty() || record.signingDigest.isEmpty()) {
                            discardedInsecureIdentity++;
                            continue;
                        }
                        loaded.put(record.key(), record);
                    } catch (IllegalArgumentException malformedRecord) {
                        discardedMalformed++;
                    }
                }
            }
        }
        records = loaded;
        return new LoadResult(new ArrayList<>(records.values()), discardedOneTime,
                discardedInsecureIdentity, discardedMalformed);
    }

    synchronized void replaceForUidMode(int userId, int uid, int serverMode,
            List<GrantRecord> replacements) throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> record.userId == userId && record.uid == uid
                && record.serverMode == serverMode);
        for (GrantRecord record : replacements) {
            if (record.userId != userId || record.uid != uid || record.serverMode != serverMode
                    || !record.isDurable()) {
                throw new IllegalArgumentException("replacement identity or durability mismatch");
            }
            if (record.packageName.isEmpty() || record.signingDigest.isEmpty()) {
                throw new IllegalArgumentException("durable grants require package and signing identity");
            }
            validateField(record.packageName);
            validateField(record.signingDigest);
            next.put(record.key(), record);
        }
        commit(next);
    }

    synchronized void removePackage(int userId, int uid, String packageName) throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> record.userId == userId && record.uid == uid
                && record.packageName.equals(packageName));
        commit(next);
    }

    synchronized void removeUid(int userId, int uid) throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> record.userId == userId && record.uid == uid);
        commit(next);
    }

    synchronized void replaceExact(GrantRecord replacement) throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> record.key().equals(replacement.key()));
        if (!replacement.isDurable() || replacement.packageName.isEmpty()
                || replacement.signingDigest.isEmpty()) {
            throw new IllegalArgumentException("exact durable grant identity is incomplete");
        }
        validateField(replacement.packageName);
        validateField(replacement.signingDigest);
        next.put(replacement.key(), replacement);
        commit(next);
    }

    synchronized List<GrantRecord> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(records.values()));
    }

    synchronized List<GrantRecord> pruneInvalid(Predicate<GrantRecord> isValid)
            throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> !isValid.test(record));
        if (next.size() != records.size()) commit(next);
        return Collections.unmodifiableList(new ArrayList<>(records.values()));
    }

    private void commit(TreeMap<String, GrantRecord> next) throws IOException {
        StringBuilder serialized = new StringBuilder();
        for (GrantRecord record : next.values()) {
            serialized.append(record.retryAfterMillis == 0 ? "v2 " : "v3 ").append(flagName(record.flags)).append(' ')
                    .append(record.userId).append(' ').append(record.uid).append(' ')
                    .append(modeName(record.serverMode)).append(' ')
                    .append(encode(record.packageName)).append(' ')
                    .append(encode(record.signingDigest));
            if (record.retryAfterMillis != 0) serialized.append(' ').append(record.retryAfterMillis);
            serialized.append('\n');
        }
        File parent = path.getAbsoluteFile().getParentFile();
        File temporary = new File(parent, path.getName() + ".tmp");
        boolean targetExisted = path.exists();
        byte[] originalBytes = targetExisted ? readAllBytes(path) : new byte[0];
        boolean targetReplaced = false;
        try {
            writeAndSync(temporary, serialized.toString().getBytes(StandardCharsets.UTF_8));
            replace.replace(temporary, path);
            targetReplaced = true;
            directorySync.force(parent);
            records = next;
        } catch (IOException failure) {
            if (targetReplaced) {
                try {
                    restoreTarget(parent, targetExisted, originalBytes);
                } catch (IOException restoreFailure) {
                    failure.addSuppressed(restoreFailure);
                }
            }
            throw failure;
        } finally {
            deleteQuietly(temporary);
        }
    }

    private void restoreTarget(File parent, boolean targetExisted, byte[] originalBytes)
            throws IOException {
        if (!targetExisted) {
            if (path.exists() && !path.delete()) {
                throw new IOException("failed to remove target after sync failure: " + path);
            }
            return;
        }
        File restore = new File(parent, path.getName() + ".restore");
        try {
            writeAndSync(restore, originalBytes);
            atomicReplaceFile(restore, path);
        } finally {
            deleteQuietly(restore);
        }
    }

    private static void writeAndSync(File file, byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            restrictOwnerOnly(file);
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static void restrictOwnerOnly(File file) {
        // Best-effort 0600 before data hits disk.
        file.setReadable(false, false);
        file.setReadable(true, true);
        file.setWritable(false, false);
        file.setWritable(true, true);
    }

    private static byte[] readAllBytes(File file) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] chunk = new byte[4096];
            int count;
            while ((count = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, count);
            }
        }
        return buffer.toByteArray();
    }

    private static void atomicReplaceFile(File temporary, File target) throws IOException {
        // POSIX rename(2) via File.renameTo is atomic when both files share a directory.
        if (!temporary.renameTo(target)) {
            throw new IOException("failed to atomically replace " + target + " from " + temporary);
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            // Best-effort cleanup of staging file.
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static GrantRecord parse(String line, int currentMode) {
        String[] fields = line.split("\\s+");
        boolean timed = fields[0].equals("v3");
        boolean versioned = timed || fields[0].equals("v2");
        int offset = versioned ? 1 : 0;
        if (versioned ? fields.length != (timed ? 8 : 7) : fields.length != 4 && fields.length != 5) {
            throw new IllegalArgumentException("malformed grant line: " + line);
        }
        int flag = parseFlag(fields[offset]);
        int userId = Integer.parseInt(fields[offset + 1]);
        int uid = Integer.parseInt(fields[offset + 2]);
        int mode = versioned ? parseMode(fields[offset + 3]) : currentMode;
        int packageIndex = versioned ? offset + 4 : offset + 3;
        String packageName = decode(fields[packageIndex]);
        String digest = fields.length > packageIndex + 1 ? decode(fields[packageIndex + 1]) : "";
        long retryAfter = timed ? Long.parseLong(fields[7]) : 0;
        if (timed && retryAfter <= 0) throw new IllegalArgumentException("invalid retry time");
        return new GrantRecord(userId, uid, packageName, digest, mode, flag, retryAfter);
    }

    private static int parseFlag(String value) {
        switch (value) {
            case "allow": return GrantRecord.FLAG_ALLOWED;
            case "deny": return GrantRecord.FLAG_DENIED;
            case "hidden": return GrantRecord.FLAG_HIDDEN;
            case "onetime": return GrantRecord.FLAG_ONE_TIME;
            default: throw new IllegalArgumentException("unknown grant flag: " + value);
        }
    }

    private static int parseMode(String value) {
        switch (value) {
            case "shell": return GrantRecord.MODE_SHELL;
            case "root": return GrantRecord.MODE_ROOT;
            case "module": return GrantRecord.MODE_MODULE;
            default: throw new IllegalArgumentException("unknown server mode: " + value);
        }
    }

    private static String flagName(int value) {
        switch (value) {
            case GrantRecord.FLAG_ALLOWED: return "allow";
            case GrantRecord.FLAG_DENIED: return "deny";
            case GrantRecord.FLAG_HIDDEN: return "hidden";
            default: throw new IllegalArgumentException("one-time grant is not durable");
        }
    }

    private static String modeName(int value) {
        switch (value) {
            case GrantRecord.MODE_SHELL: return "shell";
            case GrantRecord.MODE_ROOT: return "root";
            case GrantRecord.MODE_MODULE: return "module";
            default: throw new IllegalArgumentException("unknown server mode: " + value);
        }
    }

    private static String encode(String value) { return value.isEmpty() ? "_" : value; }
    private static String decode(String value) { return value.equals("_") ? "" : value; }

    private static void validateField(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                throw new IllegalArgumentException("grant fields cannot contain whitespace");
            }
        }
    }

    private static void forceDirectory(File directory) throws IOException {
        if (directory == null) return;
        if (forceDirectoryWithAndroidOs(directory)) return;
        forceDirectoryWithNioReflection(directory);
    }

    /** Android API 21+ directory fsync without compile-time android.jar dependency. */
    private static boolean forceDirectoryWithAndroidOs(File directory) throws IOException {
        FileDescriptor fd = null;
        Method closeMethod = null;
        try {
            Class<?> osClass = Class.forName("android.system.Os");
            Class<?> osConstants = Class.forName("android.system.OsConstants");
            int oRdonly = osConstants.getField("O_RDONLY").getInt(null);
            Method openMethod = osClass.getMethod("open", String.class, int.class, int.class);
            Method fsyncMethod = osClass.getMethod("fsync", FileDescriptor.class);
            closeMethod = osClass.getMethod("close", FileDescriptor.class);
            fd = (FileDescriptor) openMethod.invoke(null, directory.getPath(), oRdonly, 0);
            fsyncMethod.invoke(null, fd);
            return true;
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException("directory fsync failed for " + directory, cause);
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException
                | IllegalAccessException unavailable) {
            return false;
        } finally {
            if (fd != null && closeMethod != null) {
                try {
                    closeMethod.invoke(null, fd);
                } catch (ReflectiveOperationException ignored) {
                }
            }
        }
    }

    /** Host-JVM fallback for unit tests (keeps java.nio.file out of DEX references). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void forceDirectoryWithNioReflection(File directory) throws IOException {
        try {
            Class<?> pathClass = Class.forName("java.nio.file.Path");
            Class<?> openOptionClass = Class.forName("java.nio.file.OpenOption");
            Class<?> standardOpenOptionClass = Class.forName("java.nio.file.StandardOpenOption");
            Object path = File.class.getMethod("toPath").invoke(directory);
            Object readOption = Enum.valueOf((Class<Enum>) standardOpenOptionClass, "READ");
            Object options = Array.newInstance(openOptionClass, 1);
            Array.set(options, 0, readOption);
            Method open = FileChannel.class.getMethod("open", pathClass, options.getClass());
            try (FileChannel channel = (FileChannel) open.invoke(null, path, options)) {
                channel.force(true);
            }
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException("directory fsync failed for " + directory, cause);
        } catch (ReflectiveOperationException unavailable) {
            // Directory fsync unsupported in this runtime.
        }
    }
}
