package io.github.libreluoka.naruru;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;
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

    static int[] getDynamicColors(Context context, int forceDark) {
        if (Build.VERSION.SDK_INT < 31 || context == null) return null;
        try {
            boolean isDark;
            if (forceDark >= 0) {
                isDark = (forceDark == 1);
            } else {
                int uiMode = context.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
                isDark = (uiMode == Configuration.UI_MODE_NIGHT_YES);
            }

            int[] colors = new int[12];
            if (isDark) {
                colors[0] = context.getColor(android.R.color.system_accent1_200);
                colors[1] = context.getColor(android.R.color.system_accent1_800);
                colors[2] = context.getColor(android.R.color.system_accent1_700);
                colors[3] = context.getColor(android.R.color.system_accent1_100);
                colors[4] = context.getColor(android.R.color.system_accent2_200);
                colors[5] = context.getColor(android.R.color.system_neutral1_900);
                colors[6] = context.getColor(android.R.color.system_neutral2_700);
                colors[7] = context.getColor(android.R.color.system_neutral2_400);
                colors[8] = context.getColor(android.R.color.system_accent1_200);
                colors[9] = context.getColor(android.R.color.system_neutral1_900);
                colors[10] = context.getColor(android.R.color.system_neutral1_100);
                colors[11] = context.getColor(android.R.color.system_neutral2_200);
            } else {
                colors[0] = context.getColor(android.R.color.system_accent1_600);
                colors[1] = context.getColor(android.R.color.system_accent1_0);
                colors[2] = context.getColor(android.R.color.system_accent1_100);
                colors[3] = context.getColor(android.R.color.system_accent1_900);
                colors[4] = context.getColor(android.R.color.system_accent2_600);
                colors[5] = context.getColor(android.R.color.system_neutral1_10);
                colors[6] = context.getColor(android.R.color.system_neutral2_100);
                colors[7] = context.getColor(android.R.color.system_neutral2_500);
                colors[8] = context.getColor(android.R.color.system_accent1_600);
                colors[9] = context.getColor(android.R.color.system_neutral1_10);
                colors[10] = context.getColor(android.R.color.system_neutral1_900);
                colors[11] = context.getColor(android.R.color.system_neutral2_700);
            }
            return colors;
        } catch (Exception e) {
            Log.e(TAG, "getDynamicColors failed", e);
            return null;
        }
    }

    static void configureSystemBars(Activity activity, boolean lightBg) {
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            Window window = activity.getWindow();
            if (window == null) return;

            WindowCompat.setDecorFitsSystemWindows(window, false);
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(window, window.getDecorView());
            controller.setAppearanceLightStatusBars(lightBg);
            controller.setAppearanceLightNavigationBars(lightBg);

            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        });
    }

    static void copyToClipboard(Context context, String text) {
        if (context == null) return;
        context.getMainExecutor().execute(() -> {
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
