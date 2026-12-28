package io.github.libreluoka.naruru;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import com.topjohnwu.superuser.Shell;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class RootStartup {
    static final String SETTING = "root_auto_start";
    private static final String PREFS = "root-startup";
    private static final int LOG_LIMIT = 8192;

    interface ShellSession extends AutoCloseable {
        boolean isRoot();

        int exec(String command, List<String> output);

        @Override
        void close();
    }

    interface Host {
        boolean isEnabled();

        Path filesDir();

        long nowMillis();

        String selectAbi() throws IOException;

        void copyAsset(String asset, File destination) throws IOException;

        ShellSession openShell();

        void record(String text);

        void warn(String message, Throwable error);
    }

    private static SharedPreferences preferences(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, 0);
    }

    static boolean enabled(Context context) {
        return Process.myUid() / 100000 == 0
                && preferences(context).getBoolean(SETTING, false);
    }

    static void setEnabled(Context context, boolean enabled) {
        if (!preferences(context).edit().putBoolean(SETTING, enabled).commit()) {
            record(context, "Could not save automatic root startup preference");
        }
    }

    static String lastResult(Context context) {
        return preferences(context).getString("last_result", "");
    }

    static void record(Context context, String text) {
        String bounded = text.length() > LOG_LIMIT ? text.substring(text.length() - LOG_LIMIT) : text;
        preferences(context).edit().putString("last_result", bounded).commit();
        Log.i("LuokaRootStartup", bounded);
    }

    static void request(Context context) {
        if (!enabled(context)) return;
        try {
            context.startForegroundService(new Intent(context, RootStartupService.class));
        } catch (RuntimeException error) {
            record(context, "Automatic root startup could not begin: " + error.getMessage());
        }
    }

    static synchronized void run(Context context) {
        Context storage = context.createDeviceProtectedStorageContext();
        runWith(new Host() {
            @Override
            public boolean isEnabled() {
                return enabled(context);
            }

            @Override
            public Path filesDir() {
                return storage.getFilesDir().toPath();
            }

            @Override
            public long nowMillis() {
                return System.currentTimeMillis();
            }

            @Override
            public String selectAbi() throws IOException {
                for (String candidate : Build.SUPPORTED_ABIS) {
                    String[] files = context.getAssets().list("server/" + candidate);
                    if (files != null && files.length > 0) return candidate;
                }
                return null;
            }

            @Override
            public void copyAsset(String asset, File destination) throws IOException {
                copy(context, asset, destination);
            }

            @Override
            public ShellSession openShell() {
                Shell shell = Shell.Builder.create().setTimeout(10).build();
                return new ShellSession() {
                    @Override
                    public boolean isRoot() {
                        return shell.isRoot();
                    }

                    @Override
                    public int exec(String command, List<String> output) {
                        Shell.Result result = shell.newJob().add(command).to(output, output).exec();
                        return result.getCode();
                    }

                    @Override
                    public void close() {
                        try {
                            shell.close();
                        } catch (IOException ignored) {
                        }
                    }
                };
            }

            @Override
            public void record(String text) {
                RootStartup.record(context, text);
            }

            @Override
            public void warn(String message, Throwable error) {
                Log.w("LuokaRootStartup", message, error);
            }
        });
    }

    static synchronized void runWith(Host host) {
        if (!host.isEnabled()) return;
        File staging = null;
        try {
            staging = RootStartupFiles.create(host.filesDir(), host.nowMillis()).toFile();
            String abi = host.selectAbi();
            if (abi == null) throw new IOException("No compatible root server ABI");
            host.copyAsset("start.sh", new File(staging, "start.sh"));
            host.copyAsset("libreluoka_hybrid.dex", new File(staging, "libreluoka_hybrid.dex"));
            File nativeDir = new File(staging, "server/" + abi);
            if (!nativeDir.mkdirs()) throw new IOException("Cannot stage native artifacts");
            for (String name : new String[] {"liblibreluoka_server_jni.so", "libreluoka_process_launcher"}) {
                host.copyAsset("server/" + abi + "/" + name, new File(nativeDir, name));
            }
            Files.write(new File(staging, "hybrid_abi").toPath(), abi.getBytes(StandardCharsets.UTF_8));
            if (!host.isEnabled()) return;
            host.record("Starting root server after boot or package update");
            List<String> output = new ArrayList<>();
            try (ShellSession shell = host.openShell()) {
                if (!shell.isRoot()) {
                    throw new IOException("Root permission is unavailable; open Luoka and allow root");
                }
                if (!host.isEnabled()) return;
                String command = "/system/bin/timeout 25 sh " + quote(new File(staging, "start.sh").getPath())
                        + " --background --all --if-stopped --app-files=" + quote(staging.getPath());
                int exitCode = shell.exec(command, output);
                host.record("Automatic root startup exit=" + exitCode + "\n"
                        + String.join("\n", output));
            }
        } catch (Exception error) {
            host.record("Automatic root startup failed: " + error.getMessage());
        } finally {
            if (staging != null) {
                try {
                    RootStartupFiles.remove(staging.toPath());
                } catch (IOException error) {
                    host.warn("Could not remove startup staging", error);
                }
            }
        }
    }

    private static void copy(Context context, String asset, File destination) throws IOException {
        try (InputStream input = context.getAssets().open(asset);
                FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.getFD().sync();
        }
        if (!destination.setReadOnly()) throw new IOException("Cannot seal " + destination.getName());
    }

    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    private RootStartup() {}
}
