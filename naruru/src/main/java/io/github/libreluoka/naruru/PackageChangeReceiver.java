package io.github.libreluoka.naruru;

public final class PackageChangeReceiver extends android.content.BroadcastReceiver {
    @Override
    public void onReceive(android.content.Context context, android.content.Intent intent) {
        String action = intent.getAction();
        if (!android.content.Intent.ACTION_PACKAGE_ADDED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_REMOVED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_FULLY_REMOVED.equals(action)
                && !android.content.Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        PendingResult pending = goAsync();
        NaruruBridge.dispatchPackageChangedAsync(intent, pending::finish);
    }
}
