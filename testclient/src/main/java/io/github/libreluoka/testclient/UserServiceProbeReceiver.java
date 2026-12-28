package io.github.libreluoka.testclient;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Test-only entry point that can run the User Service probe in a managed profile. */
public final class UserServiceProbeReceiver extends BroadcastReceiver {
    public static final String ACTION = "io.github.libreluoka.testclient.USER_SERVICE_PROBE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (ACTION.equals(intent.getAction())) {
            if ("shared-remove".equals(intent.getStringExtra("probe-mode"))) {
                UserServiceProbe.runSharedAcrossUsers(context.getApplicationContext(), true);
            } else if ("shared-join".equals(intent.getStringExtra("probe-mode"))) {
                UserServiceProbe.runSharedAcrossUsers(context.getApplicationContext(), false);
            } else if ("shared-check".equals(intent.getStringExtra("probe-mode"))) {
                UserServiceProbe.checkSharedAfterParticipantRevoke();
            } else {
                UserServiceProbe.run(context.getApplicationContext());
            }
        }
    }
}
