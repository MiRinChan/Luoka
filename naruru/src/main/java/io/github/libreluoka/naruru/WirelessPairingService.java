package io.github.libreluoka.naruru;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import androidx.core.content.ContextCompat;
import java.util.UUID;

/** Keeps discovery and pairing alive while Settings owns the pairing dialog. */
public final class WirelessPairingService extends Service {
    private static final String TAG = "WirelessPairingService";
    static final String CHANNEL = "wireless-pairing";
    private static volatile boolean active;

    static boolean canNotify(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return ApiCompat.isNotificationChannelEnabled(manager, CHANNEL);
    }

    static boolean isActive() { return active; }

    private static final String REPLY = "pairing-code";
    private static final String CANCEL = "cancel";
    private static final int NOTIFICATION = 2102;
    private static final int RESULT_NOTIFICATION = 2104;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String endpoint = "";
    private String token = "";
    private String revision = "";
    private PendingIntent replyIntent;
    private PendingIntent cancelIntent;
    // A stale dismissal must never start a service or cancel a later pairing session.
    private final String dismissAction = "io.github.libreluoka.DISMISS_PAIRING." + UUID.randomUUID();
    private final BroadcastReceiver notificationChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (dismissAction.equals(intent.getAction()) || !canNotify(context)) finish(null);
        }
    };
    private boolean submitted;
    private boolean destroyed;
    private long discoveryGeneration = -1;
    private boolean finishing;
    private final Runnable expire = () -> {
        finish(getString(R.string.wireless_pairing_expired));
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) {
            Log.w(TAG, "NotificationManager unavailable; stopping wireless pairing service");
            stopSelf();
            return;
        }
        try {
            manager.cancel(RESULT_NOTIFICATION);
            ApiCompat.ensureNotificationChannel(manager, CHANNEL,
                    getString(R.string.wireless_pairing_title), NotificationManager.IMPORTANCE_DEFAULT);
            if (!canNotify(this)) {
                stopSelf();
                return;
            }
            IntentFilter changes = new IntentFilter(dismissAction);
            changes.addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED);
            changes.addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED);
            ContextCompat.registerReceiver(this, notificationChanges, changes,
                    ContextCompat.RECEIVER_NOT_EXPORTED);
            cancelIntent = PendingIntent.getBroadcast(this, 2103,
                    new Intent(dismissAction).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
            ApiCompat.startForegroundCompat(this, NOTIFICATION, notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not start foreground wireless pairing service", error);
            stopSelf();
            return;
        }
        WirelessAdbController.initialize(this);
        WirelessAdbController.observeNotifications(() -> main.post(this::refresh));
        active = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!active || intent == null) { stopSelf(startId); return START_NOT_STICKY; }
        if (CANCEL.equals(intent.getAction()) || !canNotify(this)) {
            finish(null);
        } else if (REPLY.equals(intent.getAction())) {
            if (discoveryGeneration < 0) {
                stopSelf();
                return START_NOT_STICKY;
            }
            Bundle input = RemoteInput.getResultsFromIntent(intent);
            CharSequence code = input == null ? null : input.getCharSequence(REPLY);
            String[] current = WirelessAdbController.notificationState();
            if (submitted || endpoint.isEmpty() || !endpoint.equals(current[1])
                    || !revision.equals(current[3])
                    || !token.equals(intent.getStringExtra("token"))) {
                refresh();
                return START_NOT_STICKY;
            }
            if (code == null || !code.toString().matches("[0-9]{6}")) {
                NotificationManager manager = getSystemService(NotificationManager.class);
                if (manager != null) {
                    manager.notify(NOTIFICATION,
                            notification(R.string.wireless_pairing_invalid_code));
                }
                return START_NOT_STICKY;
            }
            submitted = true;
            if (replyIntent != null) replyIntent.cancel();
            main.removeCallbacks(expire);
            main.postDelayed(expire, 45_000);
            WirelessAdbController.pair(this, endpoint, code.toString());
        } else if (!submitted && !finishing) {
            main.removeCallbacks(expire);
            main.postDelayed(expire, 120_000);
            discoveryGeneration = WirelessAdbController.beginForegroundDiscovery();
        }
        return START_NOT_STICKY;
    }

    private void refresh() {
        if (destroyed || finishing) return;
        if (!canNotify(this)) {
            finish(null);
            return;
        }
        String[] state = WirelessAdbController.notificationState();
        if ("0".equals(state[2]) && !state[4].isEmpty()) {
            int message = state[4].startsWith("Wireless start command completed")
                    ? R.string.wireless_started : "Paired device not found".equals(state[4])
                    ? R.string.wireless_not_found : R.string.wireless_start_failed;
            finish(getString(message));
            return;
        }
        if (submitted && "0".equals(state[2])) {
            finish(getString("1".equals(state[5])
                    ? R.string.wireless_paired : R.string.wireless_pair_failed));
            return;
        }
        if (!submitted && (!endpoint.equals(state[1]) || !revision.equals(state[3]))) {
            if (replyIntent != null) replyIntent.cancel();
            endpoint = state[1];
            revision = state[3];
            token = UUID.randomUUID().toString();
            replyIntent = null;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION, notification());
    }

    private Notification notification() {
        return notification(submitted ? progressMessage()
                : endpoint.isEmpty() ? R.string.wireless_pairing_wait
                : R.string.wireless_pairing_reply_hint);
    }

    private int progressMessage() {
        String status = WirelessAdbController.notificationState()[0];
        if ("Looking for paired device".equals(status)) return R.string.wireless_finding_paired;
        if (status.startsWith("Connecting to the paired")) return R.string.wireless_connecting;
        if (status.startsWith("Wireless start command completed")) return R.string.wireless_started;
        return R.string.wireless_pairing_busy;
    }

    private Notification notification(int message) {
        int heading = submitted ? R.string.wireless_pairing_title : endpoint.isEmpty()
                ? R.string.wireless_search_pairing : R.string.wireless_found_pairing;
        Notification.Builder builder = ApiCompat.newNotificationBuilder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(heading))
                .setContentText(getString(message))
                .setStyle(new Notification.BigTextStyle().bigText(getString(message)))
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setDeleteIntent(cancelIntent)
                .setOnlyAlertOnce(true);
        ApiCompat.setForegroundServiceImmediate(builder);
        if (!submitted && !endpoint.isEmpty()) {
            if (replyIntent == null) {
                Intent intent = new Intent(this, WirelessPairingService.class).setAction(REPLY)
                        .setData(Uri.parse("luoka-pairing:" + token)).putExtra("token", token);
                replyIntent = PendingIntent.getService(
                        this, 2102, intent, ApiCompat.pendingIntentMutableFlag());
            }
            Notification.Action.Builder replyAction = new Notification.Action.Builder(null,
                    getString(R.string.wireless_pairing_enter_code), replyIntent)
                    .addRemoteInput(new RemoteInput.Builder(REPLY)
                            .setLabel(getString(R.string.wireless_pairing_enter_code)).build());
            ApiCompat.setAuthenticationRequired(replyAction, true);
            ApiCompat.setSemanticActionReply(replyAction);
            builder.addAction(replyAction.build());
        }
        if (!submitted) builder.addAction(new Notification.Action.Builder(null,
                getString(android.R.string.cancel), cancelIntent).build());
        return builder.build();
    }

    private void finish(String result) {
        if (destroyed || finishing) return;
        finishing = true;
        if (submitted) WirelessAdbController.cancelPairing();
        active = false;
        WirelessAdbController.observeNotifications(null);
        main.removeCallbacks(expire);
        if (replyIntent != null) replyIntent.cancel();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (result == null || !canNotify(this)) {
            stopSelf();
            return;
        }
        PendingIntent open = PendingIntent.getActivity(this, 2102,
                new Intent(this, NaruruActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = ApiCompat.newNotificationBuilder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.wireless_pairing_title))
                .setContentIntent(open).setAutoCancel(true).setContentText(result)
                .setStyle(new Notification.BigTextStyle().bigText(result));
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(RESULT_NOTIFICATION, builder.build());
        stopSelf();
    }

    @Override public void onTimeout(int startId) { finish(getString(R.string.wireless_pairing_expired)); }
    @Override public void onTimeout(int startId, int type) { onTimeout(startId); }
    @Override public void onDestroy() {
        destroyed = true;
        active = false;
        main.removeCallbacksAndMessages(null);
        if (cancelIntent != null) {
            cancelIntent.cancel();
            unregisterReceiver(notificationChanges);
        }
        if (replyIntent != null) replyIntent.cancel();
        WirelessAdbController.observeNotifications(null);
        if (submitted && !finishing) WirelessAdbController.cancelPairing();
        WirelessAdbController.stopForegroundDiscovery(discoveryGeneration);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
