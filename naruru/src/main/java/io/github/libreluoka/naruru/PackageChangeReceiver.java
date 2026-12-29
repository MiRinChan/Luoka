package io.github.libreluoka.naruru;

import android.util.Log;

public final class PackageChangeReceiver extends android.content.BroadcastReceiver {
    private static final String TAG = "PackageChangeReceiver";

    @Override
    public void onReceive(android.content.Context context, android.content.Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!android.content.Intent.ACTION_PACKAGE_ADDED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_REMOVED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_FULLY_REMOVED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        PendingResult pending = goAsync();
        try {
            NaruruBridge.dispatchPackageChangedAsync(intent, pending::finish);
        } catch (RuntimeException error) {
            Log.w(TAG, "Failed to dispatch package change", error);
            pending.finish();
        }
    }
}
