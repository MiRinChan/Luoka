package io.github.libreluoka.testclient;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Real Shizuku-API client used to exercise the full permission round trip:
 * attach (handled inside the Shizuku library on binder receipt) →
 * checkSelfPermission → requestPermission → onRequestPermissionResult.
 *
 * This is NOT a simplified probe: it uses the public Shizuku API so the server
 * must implement the real callback contract (dispatchRequestPermissionResult).
 */
public class MainActivity extends Activity {

    private static final String TAG = "LibreLuokaClient";
    private static final int REQUEST_CODE = 4242;

    // Shizuku IShizukuService descriptor + system-property wire codes.
    private static final String SERVICE_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final int CODE_GET_VERSION = 3;
    private static final int CODE_GET_UID = 4;
    private static final int CODE_GET_SELINUX_CONTEXT = 9;
    private static final int CODE_GET_SYSTEM_PROPERTY = 10;
    private static final int CODE_SET_SYSTEM_PROPERTY = 11;
    // A shell-writable system property key (debug.* is settable under the shell
    // SELinux domain; persist.sys.* is not).
    private static final String TEST_PROP = "debug.libreluoka.test";
    // A well-known read-only property to verify the get path independently.
    private static final String READ_PROP = "ro.build.version.sdk";

    private TextView textView;

    private final Shizuku.OnBinderReceivedListener receivedListener = () -> {
        Log.i(TAG, "binder received");
        PermissionCallbackProbe.onBinderReceived();
        if ("remote-process-immediate".equals(getIntent().getStringExtra("autotest"))) {
            RemoteProcessProbe.runImmediateCallback(
                    getIntent().getStringExtra("probe-run"));
        }
        refreshStatus();
    };
    private final Shizuku.OnBinderDeadListener deadListener =
            () -> updateStatus("Binder dead");
    private final Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, grantResult) -> {
                boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
                Log.i(TAG, "onRequestPermissionResult: code=" + requestCode
                        + " granted=" + granted);
                PermissionCallbackProbe.callback(requestCode, grantResult);
                updateStatus("onRequestPermissionResult code=" + requestCode
                        + " granted=" + granted);
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 64, 32, 32);

        textView = new TextView(this);
        textView.setTextSize(16);
        root.addView(textView);

        Button checkBtn = new Button(this);
        checkBtn.setText("checkSelfPermission");
        checkBtn.setOnClickListener(v -> doCheckSelfPermission());
        root.addView(checkBtn);

        Button reqBtn = new Button(this);
        reqBtn.setText("requestPermission");
        reqBtn.setOnClickListener(v -> doRequestPermission());
        root.addView(reqBtn);

        Button propBtn = new Button(this);
        propBtn.setText("test system property");
        propBtn.setOnClickListener(v -> doSystemPropertyRoundTrip());
        root.addView(propBtn);

        Button npBtn = new Button(this);
        npBtn.setText("Shizuku.newProcess");
        npBtn.setOnClickListener(v -> doNewProcessRealApi());
        root.addView(npBtn);

        setContentView(root);

        Shizuku.addBinderReceivedListener(receivedListener);
        Shizuku.addBinderDeadListener(deadListener);
        Shizuku.addRequestPermissionResultListener(permissionListener);
        updateStatus("Waiting for Luoka server...");
        Log.i(TAG, "client activity created");

        // Automated verification hook: launch with
        // `-e autotest sysprop` to run the system-property round trip once the
        // binder is available, without needing a UI tap. Poll for the binder so
        // we do not race the provider delivery.
        runRequestedAutotest();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        runRequestedAutotest();
    }

    private void runRequestedAutotest() {
        String autotest = getIntent().getStringExtra("autotest");
        if ("sysprop".equals(autotest) || "newprocess".equals(autotest)
                || "binder-contract".equals(autotest)
                || "attach-boundary-legacy".equals(autotest)
                || "attach-boundary-modern".equals(autotest)
                || "attach-boundary-death".equals(autotest)
                || "provider-attach-unknown".equals(autotest)
                || "provider-attach-denied".equals(autotest)
                || "multiprocess".equals(autotest)
                || "remote-process-lifecycle".equals(autotest)
                || "remote-process-owner".equals(autotest)
                || "remote-process-destroy".equals(autotest)
                || "remote-process-natural".equals(autotest)
                || "remote-process-fast-fork".equals(autotest)
                || "remote-process-immediate".equals(autotest)
                || "remote-process-concurrent".equals(autotest)
                || "remote-process-stress".equals(autotest)
                || "rish".equals(autotest)
                || "rish-hold".equals(autotest)
                || "rish-denied".equals(autotest)
                || "rish-permit".equals(autotest)
                || "rish-permit-hold".equals(autotest)
                || "rish-capability-revoked".equals(autotest)
                || "permission-queue".equals(autotest)
                || "permission-flood".equals(autotest)
                || "permission-hang-probe".equals(autotest)
                || "permission-hang-authorized".equals(autotest)
                || "permission-rationale-check".equals(autotest)
                || "permission-rationale-request".equals(autotest)
                || "remote-permission-check".equals(autotest)
                || "server-identity-check".equals(autotest)
                || "session-only".equals(autotest)
                || "session-retry".equals(autotest)
                || "user-service".equals(autotest)
                || "user-service-nondaemon".equals(autotest)
                || "user-service-daemon".equals(autotest)
                || "user-service-server-death".equals(autotest)
                || "user-service-bit32".equals(autotest)
                || "user-service-pending-peek".equals(autotest)
                || "user-service-shared".equals(autotest)
                || "user-service-debuggable".equals(autotest)
                || "user-service-slow-destroy".equals(autotest)
                || "user-service-stdout-flood".equals(autotest)) {
            waitForBinderThenRun(autotest, 0);
        }
    }

    private void waitForBinderThenRun(String autotest, int attempt) {
        if (Shizuku.pingBinder()) {
            if ("provider-attach-unknown".equals(autotest)
                    || "provider-attach-denied".equals(autotest)) {
                BinderContractProbe.runDeniedAttach(autotest);
            } else if ("newprocess".equals(autotest)) {
                doNewProcessRealApi();
            } else if ("attach-boundary-legacy".equals(autotest) || "attach-boundary-modern".equals(autotest)
                    || "attach-boundary-death".equals(autotest)) {
                Intent service = new Intent(this, AttachBoundaryProbeService.class);
                Bundle extras = new Bundle();
                extras.putBinder("server", Shizuku.getBinder());
                service.putExtras(extras);
                service.putExtra("legacy", "attach-boundary-legacy".equals(autotest));
                service.putExtra("await-death", "attach-boundary-death".equals(autotest));
                startService(service);
            } else if ("binder-contract".equals(autotest)) {
                BinderContractProbe.run();
                Intent service = new Intent(this, UnattachedProbeService.class);
                Bundle extras = new Bundle();
                extras.putBinder("server", Shizuku.getBinder());
                service.putExtras(extras);
                startService(service);
            } else if ("multiprocess".equals(autotest)) {
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Log.e(TAG, "Main process did not receive its grant");
                    return;
                }
                Log.i(TAG, "MULTIPROCESS_MAIN PASS pid=" + android.os.Process.myPid());
                startService(new Intent(this, MultiprocessProbeService.class));
            } else if ("remote-process-lifecycle".equals(autotest)) {
                RemoteProcessProbe.runLifecycle(getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-owner".equals(autotest)) {
                RemoteProcessProbe.runOwner(
                        getIntent().getStringExtra("descendant-path"),
                        getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-destroy".equals(autotest)) {
                RemoteProcessProbe.runDestroy(
                        getIntent().getStringExtra("descendant-path"),
                        getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-natural".equals(autotest)) {
                RemoteProcessProbe.runNaturalExit(
                        getIntent().getStringExtra("descendant-path"),
                        getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-fast-fork".equals(autotest)) {
                RemoteProcessProbe.runFastFork(
                        getIntent().getStringExtra("descendant-path"),
                        getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-immediate".equals(autotest)) {
                RemoteProcessProbe.runImmediateCallback(
                        getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-concurrent".equals(autotest)) {
                RemoteProcessProbe.runConcurrentWaits(getIntent().getStringExtra("probe-run"));
            } else if ("remote-process-stress".equals(autotest)) {
                RemoteProcessProbe.runStress(getIntent().getStringExtra("probe-run"));
            } else if ("rish".equals(autotest)) {
                RishProbe.run(getIntent().getStringExtra("probe-run"));
            } else if ("rish-hold".equals(autotest)) {
                RishProbe.runHold(getIntent().getStringExtra("descendant-path"),
                        getIntent().getStringExtra("probe-run"));
            } else if ("rish-denied".equals(autotest)) {
                RishProbe.runDenied(getIntent().getStringExtra("probe-run"));
            } else if ("permission-queue".equals(autotest)) {
                Shizuku.requestPermission(7001);
                Shizuku.requestPermission(7002);
                Log.i(TAG, "PERMISSION requested codes=7001,7002");
            } else if ("permission-flood".equals(autotest)) {
                int firstCode = getIntent().getIntExtra("first-code", 7100);
                Intent serviceA = new Intent(this, MultiprocessProbeService.class);
                serviceA.putExtra("probe-mode", "permission-flood");
                serviceA.putExtra("first-code", firstCode + 100);
                startService(serviceA);
                Intent serviceB = new Intent(this, PermissionFloodProbeService.class);
                serviceB.putExtra("first-code", firstCode + 200);
                startService(serviceB);
                PermissionFlood.runAsync("activity", firstCode);
            } else if ("permission-hang-probe".equals(autotest)) {
                int firstCode = getIntent().getIntExtra("first-code", 7200);
                Intent serviceA = new Intent(this, MultiprocessProbeService.class);
                serviceA.putExtra("probe-mode", "permission-flood");
                serviceA.putExtra("first-code", firstCode);
                startService(serviceA);
                Intent serviceB = new Intent(this, PermissionFloodProbeService.class);
                serviceB.putExtra("probe-label", "service-b");
                serviceB.putExtra("first-code", firstCode + 100);
                startService(serviceB);
                Intent serviceC = new Intent(this, PermissionFloodProbeServiceTwo.class);
                serviceC.putExtra("probe-label", "service-c");
                serviceC.putExtra("first-code", firstCode + 200);
                startService(serviceC);
            } else if ("permission-hang-authorized".equals(autotest)) {
                IBinder server = Shizuku.getBinder();
                new Thread(() -> {
                    try {
                        long started = android.os.SystemClock.elapsedRealtime();
                        int version = transactInt(server, CODE_GET_VERSION);
                        int permission = Shizuku.checkRemotePermission("android.permission.DUMP");
                        long elapsed = android.os.SystemClock.elapsedRealtime() - started;
                        if (elapsed >= 2000) {
                            throw new IllegalStateException("authorized calls took " + elapsed + "ms");
                        }
                        Log.i(TAG, "PERMISSION_PROVIDER_HANG_AUTHORIZED version=" + version
                                + " permission=" + permission + " elapsed_ms=" + elapsed);
                    } catch (Throwable failure) {
                        Log.e(TAG, "PERMISSION_PROVIDER_HANG_AUTHORIZED FAIL", failure);
                    }
                }, "permission-hang-authorized").start();
            } else if ("permission-rationale-check".equals(autotest)) {
                boolean rationale = Shizuku.shouldShowRequestPermissionRationale();
                Log.i(TAG, "PERMISSION rationale=" + rationale);
            } else if ("permission-rationale-request".equals(autotest)) {
                Shizuku.requestPermission(7020);
                Log.i(TAG, "PERMISSION requested code=7020");
            } else if ("remote-permission-check".equals(autotest)) {
                try {
                    int result = Shizuku.checkRemotePermission("android.permission.DUMP");
                    Log.i(TAG, "PERMISSION remote_check=result:" + result);
                } catch (Throwable error) {
                    Log.i(TAG, "PERMISSION remote_check=error:"
                            + error.getClass().getSimpleName());
                }
            } else if ("server-identity-check".equals(autotest)) {
                doServerIdentityCheck();
            } else if ("session-only".equals(autotest)) {
                Shizuku.requestPermission(7010);
                Log.i(TAG, "PERMISSION requested code=7010");
            } else if ("session-retry".equals(autotest)) {
                PermissionCallbackProbe.runNewClientRetry();
            } else if ("user-service".equals(autotest)) {
                UserServiceProbe.run(this);
            } else if ("user-service-nondaemon".equals(autotest)) {
                UserServiceProbe.runNonDaemon(this);
            } else if ("user-service-daemon".equals(autotest)) {
                UserServiceProbe.runDaemon(this);
            } else if ("user-service-server-death".equals(autotest)) {
                UserServiceProbe.runServerDeath(this);
            } else if ("user-service-bit32".equals(autotest)) {
                UserServiceProbe.runBit32(this);
            } else if ("user-service-pending-peek".equals(autotest)) {
                UserServiceProbe.runPendingPeek(this);
            } else if ("user-service-shared".equals(autotest)) {
                UserServiceProbe.runSharedAcrossUsers(this, false);
            } else if ("user-service-debuggable".equals(autotest)) {
                UserServiceProbe.runDebuggable(this);
            } else if ("user-service-slow-destroy".equals(autotest)) {
                UserServiceProbe.runSlowDestroy(this);
            } else if ("user-service-stdout-flood".equals(autotest)) {
                UserServiceProbe.runStdoutFlood(this);
            } else {
                doSystemPropertyRoundTrip();
            }
        } else if (attempt < 20) {
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(() -> waitForBinderThenRun(autotest, attempt + 1), 500);
        } else {
            updateStatus(autotest + ": binder never arrived");
        }
    }

    private void refreshStatus() {
        if (!Shizuku.pingBinder()) {
            updateStatus("Server not connected");
            return;
        }
        try {
            int version = Shizuku.getVersion();
            updateStatus("Connected. Server version=" + version
                    + "\nTap checkSelfPermission / requestPermission.");
        } catch (Throwable t) {
            updateStatus("Connected but getVersion failed: " + t.getMessage());
        }
    }

    private void doCheckSelfPermission() {
        try {
            int result = Shizuku.checkSelfPermission();
            boolean granted = result == PackageManager.PERMISSION_GRANTED;
            Log.i(TAG, "checkSelfPermission -> granted=" + granted);
            updateStatus("checkSelfPermission granted=" + granted);
        } catch (Throwable t) {
            Log.e(TAG, "checkSelfPermission failed", t);
            updateStatus("checkSelfPermission error: " + t.getMessage());
        }
    }

    private void doServerIdentityCheck() {
        try {
            IBinder binder = Shizuku.getBinder();
            int version = transactInt(binder, CODE_GET_VERSION);
            int uid = transactInt(binder, CODE_GET_UID);
            String context = transactString(binder, CODE_GET_SELINUX_CONTEXT);
            Log.i(TAG, "PERMISSION identity=version:" + version + " uid:" + uid
                    + " context:" + context);
        } catch (Throwable error) {
            Log.i(TAG, "PERMISSION identity=error:"
                    + error.getClass().getSimpleName());
        }
    }

    private static int transactInt(IBinder binder, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            binder.transact(code, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static String transactString(IBinder binder, int code) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            binder.transact(code, data, reply, 0);
            reply.readException();
            return reply.readString();
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void doRequestPermission() {
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                updateStatus("Already granted");
                return;
            }
            Log.i(TAG, "requestPermission code=" + REQUEST_CODE);
            updateStatus("requestPermission sent, awaiting result...");
            Shizuku.requestPermission(REQUEST_CODE);
        } catch (Throwable t) {
            Log.e(TAG, "requestPermission failed", t);
            updateStatus("requestPermission error: " + t.getMessage());
        }
    }

    // drive setSystemProperty (code 11) then getSystemProperty (code 10)
    // directly against the raw server binder, since the public Shizuku API does
    // not expose these. Wire matches the Shizuku AIDL:
    //   set: token + String(name) + String(value) -> readException (void)
    //   get: token + String(name) + String(def)   -> readException + readString
    // Test newProcess via the real Shizuku service binder (code 8).
    // Third-party apps call Shizuku.newProcess() which internally does:
    //   service.newProcess(cmd, env, dir) -> IRemoteProcess binder
    // We replicate that call and use the IRemoteProcess directly.
    private void doNewProcessRealApi() {
        IBinder binder = Shizuku.getBinder();
        if (binder == null) {
            updateStatus("newProcess: no binder");
            return;
        }
        try {
            Log.i(TAG, "newProcess: calling code 8 via service binder");
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            IBinder procBinder;
            try {
                data.writeInterfaceToken(SERVICE_DESCRIPTOR);
                data.writeStringArray(new String[]{"sh", "-c",
                        "echo luoka-newprocess-ok && id && whoami"});
                data.writeStringArray(null);
                data.writeString("/");
                binder.transact(CODE_NEW_PROCESS, data, reply, 0);
                reply.readException();
                procBinder = reply.readStrongBinder();
            } finally {
                reply.recycle();
                data.recycle();
            }

            if (procBinder == null) {
                updateStatus("newProcess: server returned null binder");
                return;
            }

            Log.i(TAG, "newProcess: got IRemoteProcess binder: " + procBinder);

            // Read stdout via getInputStream (code 2)
            ParcelFileDescriptor stdoutPfd = readRemotePfd(procBinder, 2);
            // Read stderr via getErrorStream (code 3)
            ParcelFileDescriptor stderrPfd = readRemotePfd(procBinder, 3);

            StringBuilder output = new StringBuilder();
            if (stdoutPfd != null) {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                new java.io.FileInputStream(stdoutPfd.getFileDescriptor())));
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
                reader.close();
                stdoutPfd.close();
            }

            StringBuilder errors = new StringBuilder();
            if (stderrPfd != null) {
                BufferedReader errReader = new BufferedReader(
                        new InputStreamReader(
                                new java.io.FileInputStream(stderrPfd.getFileDescriptor())));
                String line;
                while ((line = errReader.readLine()) != null) {
                    errors.append(line).append("\n");
                }
                errReader.close();
                stderrPfd.close();
            }

            // waitFor (code 4)
            int exitCode = waitForRemote(procBinder);

            Log.i(TAG, "newProcess: exitCode=" + exitCode
                    + " output=[" + output.toString().trim() + "]"
                    + " errors=[" + errors.toString().trim() + "]");
            updateStatus("newProcess OK\nexit=" + exitCode
                    + "\n" + output.toString().trim());

            // destroy (code 6)
            destroyRemote(procBinder);
        } catch (Throwable t) {
            Log.e(TAG, "newProcess FAILED", t);
            updateStatus("newProcess FAILED: " + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
        }
    }

    private ParcelFileDescriptor readRemotePfd(IBinder procBinder, int code) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
            procBinder.transact(code, data, reply, 0);
            reply.readException();
            int hasPfd = reply.readInt();
            if (hasPfd != 0) {
                return ParcelFileDescriptor.CREATOR.createFromParcel(reply);
            }
            return null;
        } catch (Throwable t) {
            Log.e(TAG, "readRemotePfd code=" + code + " failed", t);
            return null;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private int waitForRemote(IBinder procBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
            procBinder.transact(4, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (Throwable t) {
            Log.e(TAG, "waitForRemote failed", t);
            return -1;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void destroyRemote(IBinder procBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
            procBinder.transact(6, data, reply, 0);
            reply.readException();
        } catch (Throwable ignored) {
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void doSystemPropertyRoundTrip() {
        IBinder binder = Shizuku.getBinder();
        if (binder == null) {
            updateStatus("systemProperty: no binder");
            return;
        }
        // First verify the get path against a well-known read-only property.
        String sdkViaServer = getSystemProperty(binder, READ_PROP, "<none>");
        Log.i(TAG, "getSystemProperty(" + READ_PROP + ")=" + sdkViaServer);

        String value = "luoka-" + (System.currentTimeMillis() % 100000);
        try {
            // set
            Parcel sData = Parcel.obtain();
            Parcel sReply = Parcel.obtain();
            try {
                sData.writeInterfaceToken(SERVICE_DESCRIPTOR);
                sData.writeString(TEST_PROP);
                sData.writeString(value);
                binder.transact(CODE_SET_SYSTEM_PROPERTY, sData, sReply, 0);
                sReply.readException();
            } finally {
                sReply.recycle();
                sData.recycle();
            }
            // get back the value we set
            String readBack = getSystemProperty(binder, TEST_PROP, "<default>");
            boolean ok = value.equals(readBack);
            Log.i(TAG, "systemProperty round trip: readOnly(" + READ_PROP + ")="
                    + sdkViaServer + " set=" + value + " get=" + readBack
                    + " ok=" + ok);
            updateStatus("getSystemProperty(" + READ_PROP + ")=" + sdkViaServer
                    + "\nset=" + value + "\nget=" + readBack + "\nmatch=" + ok);
        } catch (Throwable t) {
            Log.e(TAG, "systemProperty failed", t);
            updateStatus("systemProperty error: " + t.getMessage()
                    + "\n(get " + READ_PROP + "=" + sdkViaServer + ")");
        }
    }

    // Compatibility probe: drive IShizukuService.newProcess (wire code 8)
    // directly against the raw server binder — this is exactly what the Shizuku
    // library's Shizuku.newProcess() does internally, which third-party shell
    // apps (e.g. aShellYou) rely on. Wire:
    //   token + writeStringArray(cmd) + writeStringArray(env) + writeString(dir)
    //   -> readException + readStrongBinder (IRemoteProcess)
    private static final int CODE_NEW_PROCESS = 8;

    private void doNewProcessProbe() {
        IBinder binder = Shizuku.getBinder();
        if (binder == null) {
            updateStatus("newProcess: no binder");
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeStringArray(new String[]{"sh", "-c", "echo luoka-newprocess-ok"});
            data.writeStringArray(null);
            data.writeString("/");
            boolean transacted = binder.transact(CODE_NEW_PROCESS, data, reply, 0);
            reply.readException();
            IBinder proc = reply.readStrongBinder();
            Log.i(TAG, "newProcess: transacted=" + transacted + " remoteProcess=" + proc);
            updateStatus("newProcess OK transacted=" + transacted
                    + "\nremoteProcess=" + proc);
        } catch (Throwable t) {
            Log.e(TAG, "newProcess FAILED", t);
            updateStatus("newProcess FAILED: " + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private String getSystemProperty(IBinder binder, String name, String def) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeString(name);
            data.writeString(def);
            binder.transact(CODE_GET_SYSTEM_PROPERTY, data, reply, 0);
            reply.readException();
            return reply.readString();
        } catch (Throwable t) {
            Log.e(TAG, "getSystemProperty(" + name + ") failed", t);
            return "<error:" + t.getMessage() + ">";
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void updateStatus(String status) {
        runOnUiThread(() -> textView.setText("Luoka TestClient\n\n" + status));
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(receivedListener);
        Shizuku.removeBinderDeadListener(deadListener);
        Shizuku.removeRequestPermissionResultListener(permissionListener);
        super.onDestroy();
    }
}
