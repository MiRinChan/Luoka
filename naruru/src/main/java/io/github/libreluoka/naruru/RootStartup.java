package io.github.libreluoka.naruru;

import android.content.BroadcastReceiver;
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
import java.util.ArrayList;
import java.util.List;

final class RootStartup {
    static final String SETTING = "root_auto_start";
    private static final String PREFS = "root-startup";
    private static final int LOG_LIMIT = 8192;
    private static final long[] RETRY_DELAYS_MS = {2000L, 5000L};
    private static final int FULL_TIMEOUT_SECONDS = 35;
    private static final int FAST_TIMEOUT_SECONDS = 7;

    interface ShellSession extends AutoCloseable {
        boolean isRoot();

        int exec(String command, List<String> output);

        @Override
        void close();
    }

    interface Host {
        boolean isEnabled();

        File starterFile();

        ShellSession openShell();

        void record(String text);

        void warn(String message, Throwable error);

        default long appVersionCode() {
            return -1L;
        }

        default void sleepMillis(long millis) throws InterruptedException {
            Thread.sleep(millis);
        }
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
        request(context, null);
    }

    static void request(Context context, BroadcastReceiver receiver) {
        if (!enabled(context)) return;
        try {
            ApiCompat.startForegroundServiceCompat(
                    context, new Intent(context, RootStartupService.class));
        } catch (RuntimeException error) {
            if (receiver == null) {
                record(context, "Automatic root startup could not begin: " + error.getMessage());
                return;
            }
            record(context, "Automatic root startup falling back from foreground service: "
                    + error.getMessage());
            final Context appContext = context.getApplicationContext();
            final BroadcastReceiver.PendingResult pending = receiver.goAsync();
            Thread fallback = new Thread(() -> {
                try {
                    run(appContext, false);
                } finally {
                    pending.finish();
                }
            }, "luoka-root-startup-fallback");
            try {
                fallback.start();
            } catch (RuntimeException startError) {
                pending.finish();
                record(appContext, "Automatic root startup fallback failed: "
                        + startError.getMessage());
            }
        }
    }

    static synchronized boolean run(Context context) {
        return run(context, true);
    }

    static synchronized boolean run(Context context, boolean allowRetries) {
        return run(context, allowRetries, false);
    }

    static synchronized boolean runReplace(Context context) {
        return run(context, true, true);
    }

    private static synchronized boolean run(
            Context context, boolean allowRetries, boolean replaceRunning) {
        return runWith(new Host() {
            @Override
            public boolean isEnabled() {
                return enabled(context);
            }

            @Override
            public File starterFile() {
                return NaruruAssets.getStarterFile(context);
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
            public long appVersionCode() {
                return SystemEnvironment.currentAppVersionCode(context);
            }

            @Override
            public void warn(String message, Throwable error) {
                Log.w("LuokaRootStartup", message, error);
            }
        }, allowRetries, replaceRunning);
    }

    static synchronized boolean runWith(Host host) {
        return runWith(host, true, false);
    }

    static synchronized boolean runWith(Host host, boolean allowRetries) {
        return runWith(host, allowRetries, false);
    }

    static synchronized boolean runWith(Host host, boolean allowRetries, boolean replaceRunning) {
        if (!host.isEnabled() && !replaceRunning) return false;
        try {
            File starter = host.starterFile();
            if (starter == null || !starter.isFile()) {
                throw new IOException("Native starter binary is unavailable");
            }
            if (!host.isEnabled() && !replaceRunning) return false;
            host.record(replaceRunning
                    ? "Replacing root server after package update"
                    : "Starting root server after boot or package update");
            int maxAttempts = allowRetries ? RETRY_DELAYS_MS.length + 1 : 1;
            int timeoutSeconds = allowRetries ? FULL_TIMEOUT_SECONDS : FAST_TIMEOUT_SECONDS;
            StringBuilder shellCommand = new StringBuilder(quote(starter.getAbsolutePath()))
                    .append(" --background --all");
            if (!replaceRunning) shellCommand.append(" --if-stopped");
            long versionCode = host.appVersionCode();
            if (versionCode > 0) {
                shellCommand.append(" --version-code=").append(versionCode);
            }
            String command = wrapWithTimeout(timeoutSeconds, shellCommand.toString());
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                if (!host.isEnabled() && !replaceRunning) return false;
                ShellSession shell = null;
                try {
                    shell = host.openShell();
                } catch (RuntimeException error) {
                    if (attempt + 1 < maxAttempts) {
                        host.warn("Root shell open failed on attempt " + (attempt + 1)
                                + "; retrying", error);
                        host.sleepMillis(RETRY_DELAYS_MS[attempt]);
                        continue;
                    }
                    throw new IOException(
                            "Root permission is unavailable; open Luoka and allow root", error);
                }
                try (ShellSession opened = shell) {
                    if (!opened.isRoot()) {
                        if (attempt + 1 < maxAttempts) {
                            host.warn("Root unavailable on attempt " + (attempt + 1)
                                    + "; retrying", null);
                            host.sleepMillis(RETRY_DELAYS_MS[attempt]);
                            continue;
                        }
                        throw new IOException(
                                "Root permission is unavailable; open Luoka and allow root");
                    }
                    if (!host.isEnabled() && !replaceRunning) return false;
                    List<String> output = new ArrayList<>();
                    int exitCode = opened.exec(command, output);
                    if (exitCode == 0) {
                        host.record("Automatic root startup exit=0\n"
                                + CompatIo.joinLines(output));
                        return true;
                    }
                    boolean transientExit = isTransientExitCode(exitCode);
                    if (transientExit && attempt + 1 < maxAttempts) {
                        host.warn("Automatic root startup transient exit=" + exitCode
                                + " on attempt " + (attempt + 1) + "; retrying", null);
                        host.sleepMillis(RETRY_DELAYS_MS[attempt]);
                        continue;
                    }
                    host.record("Automatic root startup exit=" + exitCode + "\n"
                            + CompatIo.joinLines(output));
                    return false;
                }
            }
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            host.record("Automatic root startup failed: interrupted");
            return false;
        } catch (Exception error) {
            host.record("Automatic root startup failed: " + error.getMessage());
            return false;
        }
    }

    static String wrapWithTimeout(int timeoutSeconds, String shellCommand) {
        return "if [ -x /system/bin/timeout ]; then /system/bin/timeout " + timeoutSeconds + " "
                + shellCommand
                + "; elif command -v timeout >/dev/null 2>&1; then timeout " + timeoutSeconds + " "
                + shellCommand
                + "; else " + shellCommand + "; fi";
    }

    private static boolean isTransientExitCode(int exitCode) {
        return exitCode == 4 || exitCode == 6 || exitCode == 7 || exitCode == 124;
    }

    static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }

    private RootStartup() {}
}
