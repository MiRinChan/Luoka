package io.github.libreluoka.naruru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class RootBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            BootStartupCoordinator.handleBootBroadcast(context, this, true);
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            BootStartupCoordinator.handleBootBroadcast(context, this, false);
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            BootStartupCoordinator.handlePackageReplaced(context);
        }
    }
}
