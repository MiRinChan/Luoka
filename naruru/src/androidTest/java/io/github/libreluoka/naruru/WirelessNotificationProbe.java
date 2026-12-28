package io.github.libreluoka.naruru;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

/** Simulates a discovery callback and checks inline reply without attempting a pairing. */
final class WirelessNotificationProbe {
    static void run(Instrumentation runner, Bundle options) {
        Context context = runner.getTargetContext();
        Bundle result = new Bundle();
        int outcome = Activity.RESULT_CANCELED;
        try {
            Activity activity = runner.startActivitySync(new Intent(context, NaruruActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (!WirelessPairingService.canNotify(activity)) throw new AssertionError("Notifications off");
            runner.runOnMainSync(() -> WirelessAdbController.discover(activity));
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (!WirelessPairingService.isActive() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50);
            }
            if (!WirelessPairingService.isActive()) throw new AssertionError("No pairing service");
            WirelessAdbController.Engine engine = WirelessAdbController.DEFAULT_ENGINE;
            runner.runOnMainSync(() -> {
                long generation = engine.currentGeneration();
                long ticket = engine.discovery.found(generation, "adb-probe", true);
                engine.onServiceResolved(generation, ticket, "adb-probe", "127.0.0.1:1", true);
            });
            Notification found = await(context, R.string.wireless_pairing_reply_hint);
            Notification.Action reply = found.actions[0];
            if (found.contentIntent != null || !reply.actionIntent.isService()
                    || reply.getSemanticAction() != Notification.Action.SEMANTIC_ACTION_REPLY
                    || !reply.isAuthenticationRequired()) throw new AssertionError("Unsafe reply target");
            RemoteInput[] inputs = reply.getRemoteInputs();
            SystemClock.sleep(Math.min(30000, Long.parseLong(options.getString("holdMillis", "0"))));
            Intent invalid = new Intent();
            Bundle digits = new Bundle();
            digits.putCharSequence(inputs[0].getResultKey(), "12");
            RemoteInput.addResultsToIntent(inputs, invalid, digits);
            reply.actionIntent.send(context, 0, invalid);
            await(context, R.string.wireless_pairing_invalid_code);
            outcome = Activity.RESULT_OK;
            result.putString("result", "WIRELESS_NOTIFICATION PASS");
        } catch (Exception | AssertionError failure) {
            result.putString("error", failure.toString());
        } finally {
            context.stopService(new Intent(context, WirelessPairingService.class));
            runner.waitForIdleSync();
            runner.finish(outcome, result);
        }
    }

    private static Notification await(Context context, int text) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (SystemClock.elapsedRealtime() < deadline) {
            for (StatusBarNotification item : manager.getActiveNotifications()) {
                Notification n = item.getNotification();
                if (WirelessPairingService.CHANNEL.equals(n.getChannelId())
                        && context.getString(text).equals(n.extras.getString(Notification.EXTRA_TEXT))) return n;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Notification missing: " + context.getString(text));
    }
}
