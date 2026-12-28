package io.github.libreluoka.naruru;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.pm.PermissionInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.util.function.BooleanSupplier;

import moe.shizuku.server.IShizukuApplication;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.ShizukuProvider;

/** Runs inside the debug manager. The replacement Binder has no manager extension. */
public final class BackendSwitchProbe extends Instrumentation {
    private Bundle options;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        options = arguments;
        start();
    }

    @Override
    public void onStart() {
        if (options != null && "wireless".equals(options.getString("probe"))) {
            WirelessNotificationProbe.run(this, options);
            return;
        }
        if (options != null && "permission".equals(options.getString("probe"))) {
            PermissionPromptProbe.run(this, options);
            return;
        }
        Bundle result = new Bundle();
        try {
            String packageName = getTargetContext().getPackageName();
            PermissionInfo marker = getTargetContext().getPackageManager()
                    .getPermissionInfo(ShizukuProvider.PERMISSION, 0);
            if (!packageName.equals(marker.packageName)
                    || marker.getProtection() != PermissionInfo.PROTECTION_SIGNATURE
                    || marker.getProtectionFlags() != 0) {
                throw new AssertionError("Expected a signature-only API permission owned by " + packageName);
            }
            NaruruBridge.init();
            Log.i("BackendSwitchProbe", "Waiting for server delivery");
            await(NaruruBridge::isConnected, "initial connection");
            await(() -> NaruruBridge.getAuthorizedAppSnapshots(getTargetContext()).length > 0,
                    "initial grant list");
            IBinder original = Shizuku.getBinder();
            int version = NaruruBridge.getServerVersion();
            Shizuku.onBinderReceived(new PublicApiBackend(), packageName);
            await(() -> Shizuku.getUid() == Process.myUid(), "public API attach");
            await(() -> !NaruruBridge.isConnected() && NaruruBridge.getServerUid() == -1
                    && NaruruBridge.getServerVersion() == -1
                    && NaruruBridge.getAuthorizedAppSnapshots(getTargetContext()).length == 0
                    && NaruruBridge.getServerDiagnostics().contains("no manager handshake"),
                    "incompatible backend diagnostics and state cleanup");
            Shizuku.onBinderReceived(original, packageName);
            await(() -> NaruruBridge.isConnected() && NaruruBridge.getServerVersion() == version
                    && !NaruruBridge.getServerDiagnostics().contains("connection rejected"),
                    "reconnection");
            result.putString("result", "BACKEND_SWITCH PASS");
            finish(Activity.RESULT_OK, result);
        } catch (Exception | AssertionError failure) {
            result.putString("error", failure.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    /** A test backend that accepts the public v13 attach and has no manager handshake. */
    private static final class PublicApiBackend extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != 18) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            IShizukuApplication client = IShizukuApplication.Stub.asInterface(data.readStrongBinder());
            Bundle options = data.readTypedObject(Bundle.CREATOR);
            if (options == null || options.getInt(ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION) != 13) {
                throw new IllegalArgumentException("Expected a public v13 attach");
            }
            Bundle identity = new Bundle();
            identity.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_VERSION, 13);
            identity.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_UID, Process.myUid());
            client.bindApplication(identity);
            reply.writeNoException();
            return true;
        }
    }

    private static void await(BooleanSupplier condition, String phase) {
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timeout during " + phase);
    }
}
