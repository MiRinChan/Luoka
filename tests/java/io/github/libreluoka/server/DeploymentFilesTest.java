package io.github.libreluoka.server;

import java.nio.file.Files;
import java.nio.file.Path;

public final class DeploymentFilesTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("luoka-deployment");
        Path grants = Files.writeString(root.resolve("libreluoka_grants_persist.txt"), "keep");
        Path log = Files.writeString(root.resolve("libreluoka_server.log"), "log");
        Path dex = Files.createFile(root.resolve("libreluoka_hybrid.dex"));
        Path jni = Files.createFile(root.resolve("liblibreluoka_server_jni.so"));
        Path launcher = Files.createFile(root.resolve("libreluoka_process_launcher"));
        if (!DeploymentFiles.remove(root.toFile()) || !DeploymentFiles.remove(root.toFile())
                || Files.exists(dex) || Files.exists(jni) || Files.exists(launcher)) {
            throw new AssertionError("incomplete or non-idempotent cleanup");
        }
        Files.createSymbolicLink(dex, grants);
        if (DeploymentFiles.remove(root.toFile()) || !Files.isSymbolicLink(dex)
                || !"keep".equals(Files.readString(grants)) || !"log".equals(Files.readString(log))) {
            throw new AssertionError("unexpected file affected");
        }
        Files.delete(dex);
        Files.delete(grants);
        Files.delete(log);
        Files.delete(root);
    }
}
