package io.github.libreluoka.naruru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import io.github.libreluoka.naruru.scripts.ScriptBus;
import rikka.shizuku.Shizuku;

/**
 * Tokenless broadcast fallback for {@code rish} launches from unprivileged terminal apps
 * (such as Termux) running in standalone {@code app_process}, where API 37 denies both
 * {@code getContentProviderExternal} and {@code ContentResolver.call}.
 *
 * <p>Returns the same live server {@link IBinder} already exposed by {@link RishProvider};
 * client authorization remains enforced by the server via {@code attachApplication},
 * {@code checkSelfPermission}, and {@code requestPermission}.
 */
public final class RishBinderReceiver extends BroadcastReceiver {
    private static final String TAG = "RishBinderReceiver";
    static final String ACTION_REQUEST_BINDER = "io.github.libreluoka.rish.REQUEST_BINDER";
    static final String EXTRA_CALLBACK_BUNDLE = "libreluoka:rish-callback-bundle";
    static final String EXTRA_CALLBACK = "libreluoka:rish-callback";
    static final String CALLBACK_DESCRIPTOR = "io.github.libreluoka.rish.IRishBinderCallback";
    static final int TRANSACTION_ON_BINDER = IBinder.FIRST_CALL_TRANSACTION;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context != null) ScriptBus.initialize(context);
        if (intent == null || !ACTION_REQUEST_BINDER.equals(intent.getAction())) {
            return;
        }
        Bundle bundle = intent.getBundleExtra(EXTRA_CALLBACK_BUNDLE);
        if (bundle == null) {
            return;
        }
        IBinder callback = bundle.getBinder(EXTRA_CALLBACK);
        if (callback == null) {
            return;
        }

        // Run pingBinder() and the callback transact off the main thread to avoid blocking ANR timers.
        PendingResult pending = goAsync();
        Thread worker = new Thread(() -> {
            try {
                replyWithLiveBinder(callback);
            } finally {
                pending.finish();
            }
        }, "rish-binder-reply");
        worker.setDaemon(true);
        try {
            worker.start();
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot start rish binder reply worker", error);
            pending.finish();
        }
    }

    static IBinder liveBinder() {
        IBinder candidate = ScriptBus.isRishEnabled() ? Shizuku.getBinder() : null;
        return candidate != null && candidate.pingBinder() ? candidate : null;
    }

    private static void replyWithLiveBinder(IBinder callback) {
        IBinder liveBinder = liveBinder();
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(CALLBACK_DESCRIPTOR);
            data.writeStrongBinder(liveBinder);
            callback.transact(TRANSACTION_ON_BINDER, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException error) {
            Log.w(TAG, "Failed to deliver server binder to rish callback", error);
        } finally {
            data.recycle();
        }
    }
}
