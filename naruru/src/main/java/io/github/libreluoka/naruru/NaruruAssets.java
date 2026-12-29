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

    private NaruruAssets() {}

    static File getStarterFile(Context context) {
        if (context == null) return null;
        ApplicationInfo info = context.getApplicationInfo();
        if (info == null || info.nativeLibraryDir == null || info.nativeLibraryDir.isEmpty()) {
            return null;
        }
        return new File(info.nativeLibraryDir, STARTER_BINARY_NAME);
    }
}
