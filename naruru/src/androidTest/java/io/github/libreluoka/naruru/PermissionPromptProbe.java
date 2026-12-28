package io.github.libreluoka.naruru;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

import java.util.UUID;

/** Exercises the real prompt without submitting any decision to the server. */
final class PermissionPromptProbe {
    static void run(Instrumentation runner, Bundle arguments) {
        Context context = runner.getTargetContext();
        Bundle result = new Bundle();
        String client = "io.github.libreluoka.testclient";
        try {
            int uid = context.getPackageManager().getPackageUid(client, 0);
            runPrompt(runner, arguments, client, uid);
        } catch (PackageManager.NameNotFoundException error) {
            result.putString("error", "Install testclient before running this probe");
            runner.finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void runPrompt(Instrumentation runner, Bundle arguments, String client, int uid) {
        Context context = runner.getTargetContext();
        Bundle result = new Bundle();
        PermissionRequest request = NaruruBridge.enqueuePermissionRequest(
                uid, Process.myPid(), uid / 100000,
                client, "", 9071, 0, UUID.randomUUID().toString());
        int code = Activity.RESULT_CANCELED;
        try {
            Intent intent = new Intent(context, PermissionDialogActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PermissionRequestIntent.put(intent, request);
            Activity dialog = runner.startActivitySync(intent);
            runner.waitForIdleSync();
            if (dialog.isFinishing() || !dialog.getWindow().getDecorView().isShown()) {
                throw new AssertionError("Permission dialog did not open");
            }
            SystemClock.sleep(Integer.parseInt(arguments.getString("holdMillis", "0")));
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            for (StatusBarNotification entry : manager.getActiveNotifications()) {
                if (request.presentationNonce.equals(entry.getTag())) {
                    throw new AssertionError("Permission prompt posted a notification");
                }
            }
            runner.runOnMainSync(dialog::finish);
            if (request.resolutionSnapshot().state != PermissionRequest.ResolutionState.PROMPT) {
                throw new AssertionError("Opening the dialog changed the decision");
            }
            result.putString("result", "PERMISSION_PROMPT PASS");
            code = Activity.RESULT_OK;
        } catch (RuntimeException | AssertionError error) {
            result.putString("error", error.toString());
        } finally {
            NaruruBridge.completeRequestAndGetNext(request.presentationId, request.presentationNonce);
            runner.finish(code, result);
        }
    }
}
