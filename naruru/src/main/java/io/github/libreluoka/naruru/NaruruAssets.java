package io.github.libreluoka.naruru;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import java.io.File;

/**
 * Resolves the bundled native starter binary inside the read-only, signature-verified
 * {@code nativeLibraryDir} so privileged startup never reads from shared external storage.
 */
final class NaruruAssets {
    static final String STARTER_BINARY_NAME = "libluoka_starter.so";
    static final String DEFAULT_ADB_START_COMMAND =
            "adb shell 'p=$(pm path moe.shizuku.privileged.api | sed -n \"1s/^package://p\"); "
                    + "d=$(dirname \"$p\"); "
                    + "for b in \"$d\"/lib/*/libluoka_starter.so; do [ -x \"$b\" ] && exec \"$b\" --background --all; done'";

    private NaruruAssets() {}

    static File getStarterFile(Context context) {
        if (context == null) return null;
        ApplicationInfo info = context.getApplicationInfo();
        if (info == null || info.nativeLibraryDir == null || info.nativeLibraryDir.isEmpty()) {
            return null;
        }
        return new File(info.nativeLibraryDir, STARTER_BINARY_NAME);
    }

    static String getStarterPath(Context context) {
        File file = getStarterFile(context);
        return file != null ? file.getAbsolutePath() : null;
    }

    static String getAdbStartCommand(Context context) {
        String path = getStarterPath(context);
        if (path == null || path.isEmpty()) {
            return DEFAULT_ADB_START_COMMAND;
        }
        return "adb shell " + RootStartup.quote(path) + " --background --all";
    }
}
