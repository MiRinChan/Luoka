package io.github.libreluoka.naruru;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.util.Log;
import android.view.Window;
import android.widget.Toast;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.util.Locale;

/**
 * Android system UI, user settings persistence, dynamic color, clipboard, and Toast helpers.
 */
final class NaruruSystemUi {
    private static final String TAG = "NaruruSystemUi";
    private static final String SETTINGS_PREFS = "settings";

    private NaruruSystemUi() {}

    static int getSetting(Context context, String key, int defaultValue) {
        if (context == null || key == null) return defaultValue;
        if (RootStartup.SETTING.equals(key)) return RootStartup.enabled(context) ? 1 : 0;
        return context.getSharedPreferences(SETTINGS_PREFS, 0).getInt(key, defaultValue);
    }

    static void setSetting(Context context, String key, int value) {
        if (context == null || key == null) return;
        if (RootStartup.SETTING.equals(key)) {
            RootStartup.setEnabled(context, value != 0);
            return;
        }
        context.getSharedPreferences(SETTINGS_PREFS, 0).edit().putInt(key, value).apply();
    }

    static String getSystemLanguage() {
        try {
            return Locale.getDefault().getLanguage();
        } catch (RuntimeException e) {
            return "en";
        }
    }

    static void copyToClipboard(Context context, String text) {
        if (context == null) return;
        ApiCompat.runOnMainThread(context, () -> {
            ClipboardManager clipboard =
                    (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            ClipData clip = ClipData.newPlainText(context.getString(R.string.app_name), text);
            clipboard.setPrimaryClip(clip);
        });
    }

    static void toast(Activity activity, int messageId, boolean lengthLong, Object... formatArgs) {
        if (activity == null) return;
        String message = activity.getString(messageId, formatArgs);
        activity.runOnUiThread(() -> Toast.makeText(activity, message,
                lengthLong ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show());
    }
}
