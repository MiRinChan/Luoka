package io.github.libreluoka.naruru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.provider.Settings;
import android.view.Window;
import android.view.WindowManager;
import androidx.annotation.RequiresApi;
import java.util.ArrayList;
import java.util.List;

/**
 * Public-SDK API 24–37 version-gating helpers. API-specific framework classes are isolated
 * inside nested helper classes so pre-31/33/34 ART never fails class verification.
 */
public final class ApiCompat {
    private ApiCompat() {}

    // ---- Pure version-policy helpers (unit-testable on host JVM) ----

    public static boolean supportsNotificationChannels(int sdkInt) {
        return sdkInt >= 26;
    }

    public static boolean usesStartForegroundService(int sdkInt) {
        return sdkInt >= 26;
    }

    public static boolean usesLegacyNotificationSettings(int sdkInt) {
        return sdkInt < 26;
    }

    public static boolean supportsLongVersionCode(int sdkInt) {
        return sdkInt >= 28;
    }

    public static boolean supportsMainExecutor(int sdkInt) {
        return sdkInt >= 28;
    }

    public static boolean supportsDisplayCutoutMode(int sdkInt) {
        return sdkInt >= 28;
    }

    public static boolean supportsSemanticAction(int sdkInt) {
        return sdkInt >= 28;
    }

    public static boolean supportsNavigationBarContrastEnforced(int sdkInt) {
        return sdkInt >= 29;
    }

    public static boolean supportsIntentIdentifier(int sdkInt) {
        return sdkInt >= 29;
    }

    public static boolean supportsTlsWirelessDebugging(int sdkInt, boolean isTvDevice) {
        return sdkInt >= 30 && !isTvDevice;
    }

    public static boolean supportsHideOverlayWindows(int sdkInt) {
        return sdkInt >= 31;
    }

    public static boolean supportsForegroundServiceImmediate(int sdkInt) {
        return sdkInt >= 31;
    }

    public static boolean supportsActionAuthRequired(int sdkInt) {
        return sdkInt >= 31;
    }

    public static boolean supportsDynamicColor(int sdkInt) {
        return sdkInt >= 31;
    }

    public static boolean supportsPostNotificationsPermission(int sdkInt) {
        return sdkInt >= 33;
    }

    public static boolean supportsBatchComponentEnabledSettings(int sdkInt) {
        return sdkInt >= 33;
    }

    public static boolean supportsParcelObtainForBinder(int sdkInt) {
        return sdkInt >= 33;
    }

    public static boolean supportsRuntimeShaderBlur(int sdkInt) {
        return sdkInt >= 33;
    }

    /** {@code specialUse} and {@code shortService} FGS types were introduced in API 34. */
    public static boolean supportsTypedStartForeground(int sdkInt) {
        return sdkInt >= 34;
    }

    public static int pendingIntentMutableFlag(int sdkInt) {
        return sdkInt >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
    }

    // ---- Android framework wrappers ----

    public static void ensureNotificationChannel(
            NotificationManager manager, String id, CharSequence name, int importance) {
        if (manager == null || Build.VERSION.SDK_INT < 26) return;
        Api26.createChannel(manager, id, name, importance);
    }

    public static boolean isNotificationChannelEnabled(NotificationManager manager, String id) {
        if (manager == null) return false;
        if (!manager.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT < 26) return true;
        return Api26.isChannelEnabled(manager, id);
    }

    @SuppressWarnings("deprecation")
    public static Notification.Builder newNotificationBuilder(Context context, String channelId) {
        if (Build.VERSION.SDK_INT >= 26) {
            return Api26.newNotificationBuilder(context, channelId);
        }
        return new Notification.Builder(context);
    }

    public static void startForegroundServiceCompat(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT >= 26) {
            Api26.startForegroundService(context, intent);
        } else {
            context.startService(intent);
        }
    }

    public static void startForegroundCompat(
            Service service, int id, Notification notification, int foregroundServiceType) {
        if (Build.VERSION.SDK_INT >= 34) {
            Api29.startForeground(service, id, notification, foregroundServiceType);
        } else {
            service.startForeground(id, notification);
        }
    }

    public static void setForegroundServiceImmediate(Notification.Builder builder) {
        if (Build.VERSION.SDK_INT >= 31) {
            Api31.setForegroundServiceImmediate(builder);
        }
    }

    public static void setSemanticActionReply(Notification.Action.Builder builder) {
        if (Build.VERSION.SDK_INT >= 28) {
            Api28.setSemanticActionReply(builder);
        }
    }

    public static void setAuthenticationRequired(Notification.Action.Builder builder, boolean required) {
        if (Build.VERSION.SDK_INT >= 31) {
            Api31.setAuthenticationRequired(builder, required);
        }
    }

    public static void setNavigationBarContrastEnforced(Window window, boolean enforced) {
        if (Build.VERSION.SDK_INT >= 29) {
            Api29.setNavigationBarContrastEnforced(window, enforced);
        }
    }

    public static void setShortEdgesCutoutMode(Window window) {
        if (Build.VERSION.SDK_INT >= 28) {
            Api28.setShortEdgesCutoutMode(window);
        }
    }

    public static void setHideOverlayWindows(Window window, boolean hide) {
        if (Build.VERSION.SDK_INT >= 31) {
            Api31.setHideOverlayWindows(window, hide);
        }
    }

    public static void runOnMainThread(Context context, Runnable task) {
        if (Build.VERSION.SDK_INT >= 28) {
            Api28.runOnMainExecutor(context, task);
        } else {
            new Handler(Looper.getMainLooper()).post(task);
        }
    }

    @SuppressWarnings("deprecation")
    public static long getLongVersionCode(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return Api28.getLongVersionCode(info);
        }
        return info.versionCode;
    }

    public static Parcel obtainParcel(IBinder target) {
        if (Build.VERSION.SDK_INT >= 33) {
            return Api33.obtainParcel(target);
        }
        return Parcel.obtain();
    }

    public static void setIntentIdentifierCompat(Intent intent, String identifier) {
        if (Build.VERSION.SDK_INT >= 29) {
            Api29.setIdentifier(intent, identifier);
        } else {
            intent.setData(Uri.fromParts("luoka-script", identifier, null));
        }
    }

    public static void setComponentEnabledStates(
            PackageManager pm, List<ComponentName> components, int state, int flags) {
        if (Build.VERSION.SDK_INT >= 33) {
            Api33.setComponentEnabledSettings(pm, components, state, flags);
            return;
        }
        for (ComponentName component : components) {
            pm.setComponentEnabledSetting(component, state, flags);
        }
    }

    public static Intent notificationSettingsIntent(Context context) {
        String pkg = context.getPackageName();
        Intent intent;
        if (Build.VERSION.SDK_INT < 26) {
            intent = new Intent("android.settings.APP_NOTIFICATION_SETTINGS")
                    .putExtra("app_package", pkg)
                    .putExtra("app_uid", context.getApplicationInfo().uid);
        } else {
            intent = Api26.notificationSettingsIntent(pkg);
        }
        if (intent.resolveActivity(context.getPackageManager()) != null) {
            return intent;
        }
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", pkg, null));
    }

    public static int pendingIntentMutableFlag() {
        return pendingIntentMutableFlag(Build.VERSION.SDK_INT);
    }

    // ---- Isolated API-level helper classes ----

    @RequiresApi(26)
    private static final class Api26 {
        static void createChannel(
                NotificationManager manager, String id, CharSequence name, int importance) {
            manager.createNotificationChannel(new NotificationChannel(id, name, importance));
        }

        static boolean isChannelEnabled(NotificationManager manager, String id) {
            NotificationChannel channel = manager.getNotificationChannel(id);
            return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        }

        static Notification.Builder newNotificationBuilder(Context context, String channelId) {
            return new Notification.Builder(context, channelId);
        }

        static void startForegroundService(Context context, Intent intent) {
            context.startForegroundService(intent);
        }

        static Intent notificationSettingsIntent(String pkg) {
            return new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg);
        }
    }

    @RequiresApi(28)
    private static final class Api28 {
        static long getLongVersionCode(PackageInfo info) {
            return info.getLongVersionCode();
        }

        static void runOnMainExecutor(Context context, Runnable task) {
            context.getMainExecutor().execute(task);
        }

        static void setShortEdgesCutoutMode(Window window) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }

        static void setSemanticActionReply(Notification.Action.Builder builder) {
            builder.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY);
        }
    }

    @RequiresApi(29)
    private static final class Api29 {
        static void setNavigationBarContrastEnforced(Window window, boolean enforced) {
            window.setNavigationBarContrastEnforced(enforced);
        }

        static void startForeground(Service service, int id, Notification notification, int type) {
            service.startForeground(id, notification, type);
        }

        static void setIdentifier(Intent intent, String identifier) {
            intent.setIdentifier(identifier);
        }
    }

    @RequiresApi(31)
    private static final class Api31 {
        static void setForegroundServiceImmediate(Notification.Builder builder) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }

        static void setAuthenticationRequired(
                Notification.Action.Builder builder, boolean required) {
            builder.setAuthenticationRequired(required);
        }

        static void setHideOverlayWindows(Window window, boolean hide) {
            window.setHideOverlayWindows(hide);
        }
    }

    @RequiresApi(33)
    private static final class Api33 {
        static Parcel obtainParcel(IBinder target) {
            return Parcel.obtain(target);
        }

        static void setComponentEnabledSettings(
                PackageManager pm, List<ComponentName> components, int state, int flags) {
            List<PackageManager.ComponentEnabledSetting> settings =
                    new ArrayList<>(components.size());
            for (ComponentName component : components) {
                settings.add(new PackageManager.ComponentEnabledSetting(component, state, flags));
            }
            pm.setComponentEnabledSettings(settings);
        }
    }
}
