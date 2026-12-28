package io.github.libreluoka.naruru;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Extracts bundled startup scripts and hybrid server binaries from APK assets
 * to the app's external files directory so {@code start.sh} can deploy them.
 */
final class NaruruAssets {
    private static final String TAG = "NaruruAssets";
    private static final String DEFAULT_START_SCRIPT_PATH =
            "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/start.sh";

    private NaruruAssets() {}

    static String getAdbStartCommand(Context context) {
        String path = DEFAULT_START_SCRIPT_PATH;
        if (context != null) {
            File filesDir = context.getExternalFilesDir(null);
            if (filesDir != null) {
                path = new File(filesDir, "start.sh").getAbsolutePath();
            }
        }
        return "adb shell sh " + path + " --background --all";
    }

    static void extractStartScript(Context context) {
        try {
            File filesDir = context.getExternalFilesDir(null);
            if (filesDir == null) {
                Log.w(TAG, "External files dir unavailable; cannot extract start.sh");
                return;
            }
            File outFile = new File(filesDir, "start.sh");
            extractAsset(context.getAssets(), "start.sh", outFile);
            outFile.setExecutable(true, false);
            Log.i(TAG, "Extracted start.sh to " + outFile.getAbsolutePath());

            // Best-effort mirror to Android/data/<pkg>/start.sh for users accustomed to the legacy path.
            File parentDir = filesDir.getParentFile();
            if (parentDir != null && (parentDir.isDirectory() || parentDir.mkdirs())) {
                try {
                    File mirrorFile = new File(parentDir, "start.sh");
                    extractAsset(context.getAssets(), "start.sh", mirrorFile);
                    mirrorFile.setExecutable(true, false);
                } catch (IOException mirrorError) {
                    Log.w(TAG, "Could not mirror start.sh to parent directory", mirrorError);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to extract start.sh", e);
        }
    }

    static void extractHybridArtifacts(Context context) {
        try {
            File filesDir = context.getExternalFilesDir(null);
            String[] abis = Build.SUPPORTED_ABIS;
            AssetManager am = context.getAssets();

            String matchedAbi = null;
            for (String abi : abis) {
                try {
                    String[] list = am.list("server/" + abi);
                    if (list != null && list.length > 0) {
                        matchedAbi = abi;
                        break;
                    }
                } catch (IOException ignored) {
                }
            }
            if (matchedAbi == null) {
                Log.w(TAG, "No hybrid server artifacts found for any supported ABI: "
                        + Arrays.toString(abis));
                return;
            }
            Log.i(TAG, "Extracting hybrid artifacts for ABI: " + matchedAbi);

            extractAsset(am, "libreluoka_hybrid.dex",
                    new File(filesDir, "libreluoka_hybrid.dex"));

            File abiDir = new File(filesDir, "server/" + matchedAbi);
            abiDir.mkdirs();
            extractAsset(am, "server/" + matchedAbi + "/liblibreluoka_server_jni.so",
                    new File(abiDir, "liblibreluoka_server_jni.so"));
            File launcher = new File(abiDir, "libreluoka_process_launcher");
            extractAsset(am, "server/" + matchedAbi + "/libreluoka_process_launcher", launcher);
            launcher.setExecutable(true, false);

            File marker = new File(filesDir, "hybrid_abi");
            try (FileOutputStream fos = new FileOutputStream(marker)) {
                fos.write(matchedAbi.getBytes(StandardCharsets.UTF_8));
            }

            Log.i(TAG, "Hybrid artifacts extracted to " + filesDir.getAbsolutePath()
                    + " (abi=" + matchedAbi + ")");
        } catch (Exception e) {
            Log.e(TAG, "Failed to extract hybrid artifacts", e);
        }
    }

    private static void extractAsset(AssetManager am, String assetPath, File outFile)
            throws IOException {
        try (InputStream in = am.open(assetPath);
             OutputStream out = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
        }
    }
}
