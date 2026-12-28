package io.github.libreluoka.server;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;

final class GrantPersistence {
    interface AtomicReplace {
        void replace(Path temporary, Path target) throws IOException;
    }

    interface DirectorySync {
        void force(Path directory) throws IOException;
    }

    static final class LoadResult {
        final List<GrantRecord> records;
        final int discardedOneTimeRecords;
        final int discardedInsecureIdentityRecords;
        final int discardedMalformedRecords;

        LoadResult(List<GrantRecord> records, int discardedOneTimeRecords,
                int discardedInsecureIdentityRecords, int discardedMalformedRecords) {
            this.records = List.copyOf(records);
            this.discardedOneTimeRecords = discardedOneTimeRecords;
            this.discardedInsecureIdentityRecords = discardedInsecureIdentityRecords;
            this.discardedMalformedRecords = discardedMalformedRecords;
        }
    }

    private final Path path;
    private final AtomicReplace replace;
    private final DirectorySync directorySync;
    private TreeMap<String, GrantRecord> records = new TreeMap<>();

    GrantPersistence(Path path) {
        this(path, (temporary, target) -> Files.move(temporary, target,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
                GrantPersistence::forceDirectory);
    }

    GrantPersistence(Path path, AtomicReplace replace) {
        this(path, replace, GrantPersistence::forceDirectory);
    }

    GrantPersistence(Path path, AtomicReplace replace, DirectorySync directorySync) {
        this.path = path;
        this.replace = replace;
        this.directorySync = directorySync;
    }

    synchronized LoadResult load(int currentServerMode) throws IOException {
        TreeMap<String, GrantRecord> loaded = new TreeMap<>();
        int discardedOneTime = 0;
        int discardedInsecureIdentity = 0;
        int discardedMalformed = 0;
        if (Files.exists(path)) {
            for (String original : Files.readAllLines(path, StandardCharsets.UTF_8)) {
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
        return List.copyOf(records.values());
    }

    synchronized List<GrantRecord> pruneInvalid(Predicate<GrantRecord> isValid)
            throws IOException {
        TreeMap<String, GrantRecord> next = new TreeMap<>(records);
        next.values().removeIf(record -> !isValid.test(record));
        if (next.size() != records.size()) commit(next);
        return List.copyOf(records.values());
    }

    private void commit(TreeMap<String, GrantRecord> next) throws IOException {
        StringBuilder serialized = new StringBuilder();
        for (GrantRecord record : next.values()) {
            serialized.append("v2 ").append(flagName(record.flags)).append(' ')
                    .append(record.userId).append(' ').append(record.uid).append(' ')
                    .append(modeName(record.serverMode)).append(' ')
                    .append(encode(record.packageName)).append(' ')
                    .append(encode(record.signingDigest)).append('\n');
        }
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        boolean targetExisted = Files.exists(path);
        byte[] originalBytes = targetExisted ? Files.readAllBytes(path) : new byte[0];
        boolean targetReplaced = false;
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = ByteBuffer.wrap(
                        serialized.toString().getBytes(StandardCharsets.UTF_8));
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            replace.replace(temporary, path);
            targetReplaced = true;
            directorySync.force(path.toAbsolutePath().getParent());
            records = next;
        } catch (IOException failure) {
            if (targetReplaced) {
                try {
                    restoreTarget(targetExisted, originalBytes);
                } catch (IOException restoreFailure) {
                    failure.addSuppressed(restoreFailure);
                }
            }
            throw failure;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void restoreTarget(boolean targetExisted, byte[] originalBytes) throws IOException {
        if (!targetExisted) {
            Files.deleteIfExists(path);
            return;
        }
        Path restore = path.resolveSibling(path.getFileName() + ".restore");
        try {
            Files.write(restore, originalBytes, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(restore, path, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(restore, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(restore);
        }
    }

    private static GrantRecord parse(String line, int currentMode) {
        String[] fields = line.split("\\s+");
        int offset = fields[0].equals("v2") ? 1 : 0;
        boolean v2 = offset == 1;
        int expected = v2 ? 7 : -1;
        if ((v2 && fields.length != expected) || (!v2 && fields.length != 4 && fields.length != 5)) {
            throw new IllegalArgumentException("malformed grant line: " + line);
        }
        int flag = parseFlag(fields[offset]);
        int userId = Integer.parseInt(fields[offset + 1]);
        int uid = Integer.parseInt(fields[offset + 2]);
        int mode = v2 ? parseMode(fields[offset + 3]) : currentMode;
        int packageIndex = v2 ? offset + 4 : offset + 3;
        String packageName = decode(fields[packageIndex]);
        String digest = fields.length > packageIndex + 1 ? decode(fields[packageIndex + 1]) : "";
        return new GrantRecord(userId, uid, packageName, digest, mode, flag);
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
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("grant fields cannot contain whitespace");
        }
    }

    private static void forceDirectory(Path directory) throws IOException {
        if (directory == null) return;
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }
}
