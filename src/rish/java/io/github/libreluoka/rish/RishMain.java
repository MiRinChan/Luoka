package io.github.libreluoka.rish;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;

import moe.shizuku.api.BinderContainer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * {@code rish} client entry point using Shizuku-API 13.1.5 binder acquisition
 * ({@code content://moe.shizuku.privileged.api.rish}, {@code getBinder}), standard
 * {@code attachApplication}/{@code checkSelfPermission}/{@code requestPermission} flow,
 * and SELinux-safe PTY stream-callback IPC.
 */
public final class RishMain {
    private static final String SERVICE_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String APPLICATION_DESCRIPTOR = "moe.shizuku.server.IShizukuApplication";
    private static final String RISH_PROVIDER_AUTHORITY = "moe.shizuku.privileged.api.rish";
    private static final Uri RISH_PROVIDER_URI =
            Uri.parse("content://" + RISH_PROVIDER_AUTHORITY);
    private static final String METHOD_GET_BINDER = "getBinder";
    private static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";
    private static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final String ACTION_REQUEST_BINDER =
            "io.github.libreluoka.rish.REQUEST_BINDER";
    private static final String EXTRA_CALLBACK_BUNDLE = "libreluoka:rish-callback-bundle";
    private static final String EXTRA_CALLBACK_BINDER = "libreluoka:rish-callback";
    private static final String BINDER_CALLBACK_DESCRIPTOR =
            "io.github.libreluoka.rish.IRishBinderCallback";
    private static final int CODE_BINDER_RESULT = IBinder.FIRST_CALL_TRANSACTION;
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final String NATIVE_LIB_NAME = "liblibreluoka_rish.so";

    private static final String KEY_ATTACH_PACKAGE_NAME = "shizuku:attach-package-name";
    private static final String KEY_ATTACH_API_VERSION = "shizuku:attach-api-version";
    private static final String KEY_ATTACH_REPLY_GRANTED =
            "shizuku:attach-reply-permission-granted";
    private static final String KEY_ATTACH_REPLY_RATIONALE =
            "shizuku:attach-reply-should-show-request-permission-rationale";
    private static final String KEY_PERMISSION_REPLY_ALLOWED =
            "shizuku:request-permission-reply-allowed";

    private static final int SERVER_API_VERSION = 13;
    private static final int CODE_BIND_APPLICATION = 2;
    private static final int CODE_DISPATCH_REQUEST_PERMISSION_RESULT = 3;
    private static final int CODE_REQUEST_PERMISSION = 15;
    private static final int CODE_CHECK_SELF_PERMISSION = 16;
    private static final int CODE_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE = 17;
    private static final int CODE_ATTACH_APPLICATION = 18;

    private static final int CREATE = 113;
    private static final int RESIZE = 114;
    private static final int EXIT_CODE = 115;
    private static final int WRITE_STDIN = 118;
    private static final int CLOSE_STDIN = 119;
    private static final int EXIT_PENDING = Integer.MAX_VALUE;
    private static final int STREAM_TRANSPORT_MAGIC = 1280461139;
    private static final int STREAM_MAX_CHUNK = 8192;
    private static final String STREAM_CALLBACK_DESCRIPTOR =
            "io.github.libreluoka.rish.IStreamCallback";
    private static final int STREAM_STDOUT = IBinder.FIRST_CALL_TRANSACTION;
    private static final int STREAM_STDERR = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int STREAM_STDOUT_CLOSE = IBinder.FIRST_CALL_TRANSACTION + 2;
    private static final int STREAM_STDERR_CLOSE = IBinder.FIRST_CALL_TRANSACTION + 3;

    private static native int nativelyGetTtyMask();
    private static native boolean nativelyEnterRawMode();
    private static native void nativelyRestoreTerminal();
    private static native long nativelyGetWindowSize();
    private static native long nativelyConsumeWindowChange();

    @SuppressWarnings("deprecation") // standalone app_process has no framework-created main Looper.
    public static void main(String[] arguments) {
        int exitCode = 1;
        boolean raw = false;
        try {
            Looper.prepareMainLooper();
            if (arguments.length == 1
                    && ("--help".equals(arguments[0]) || "-h".equals(arguments[0]))) {
                System.out.println("usage: rish [-c command] | rish exec command [args...]");
                System.exit(0);
            }
            CallerIdentity caller = createCallerContext();
            loadEmbeddedNativeLibrary(caller.context);
            IBinder server = acquireServer(caller.context, caller.packageName);

            if (!isShellOrRootUid(Process.myUid())) {
                if (!ensureClientPermission(server, caller.packageName)) {
                    System.exit(1);
                }
            }

            AtomicBoolean serverDied = new AtomicBoolean(false);
            IBinder.DeathRecipient deathRecipient = () -> serverDied.set(true);
            server.linkToDeath(deathRecipient, 0);
            try {
                int tty = nativelyGetTtyMask();
                raw = (tty & 1) != 0 && nativelyEnterRawMode();
                StreamCallback streams = new StreamCallback();
                create(server, streams, tty, arguments, environment(), workingDirectory());
                AtomicReference<Throwable> inputFailure = new AtomicReference<>();
                startInputPump(server, inputFailure);
                if (tty != 0) resize(server, nativelyGetWindowSize());
                while (true) {
                    if (serverDied.get()) {
                        throw new RemoteException("Luoka server disconnected");
                    }
                    int result = exitCode(server);
                    if (result != EXIT_PENDING) {
                        exitCode = result;
                        break;
                    }
                    Throwable inputError = inputFailure.get();
                    if (inputError != null) {
                        throw new RemoteException("rish input failed: " + describe(inputError));
                    }
                    if (tty != 0) {
                        long size = nativelyConsumeWindowChange();
                        if (size >= 0) resize(server, size);
                    }
                    Thread.sleep(40);
                }
            } finally {
                try {
                    server.unlinkToDeath(deathRecipient, 0);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable failure) {
            System.err.println("rish: " + describe(failure));
        } finally {
            if (raw) nativelyRestoreTerminal();
        }
        System.exit(exitCode);
    }

    private static boolean isShellOrRootUid(int uid) {
        return uid == 2000 || uid == 0;
    }

    private static final class CallerIdentity {
        final Context context;
        final String packageName;

        CallerIdentity(Context context, String packageName) {
            this.context = context;
            this.packageName = packageName;
        }
    }

    private static CallerIdentity createCallerContext() throws Exception {
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getDeclaredMethod("systemMain").invoke(null);
        Context system = (Context) activityThread.getDeclaredMethod("getSystemContext")
                .invoke(thread);
        int myUid = Process.myUid();
        String packageName = resolveApplicationId(system, myUid, System.getenv("RISH_APPLICATION_ID"));
        return new CallerIdentity(system.createPackageContext(packageName, 0), packageName);
    }

    private static String resolveApplicationId(Context system, int uid, String requested) {
        if (isShellOrRootUid(uid)) {
            return SHELL_PACKAGE;
        }
        String[] packages = system.getPackageManager().getPackagesForUid(uid);
        if (requested == null || requested.isEmpty() || "PKG".equals(requested)) {
            if (packages == null || packages.length == 0) {
                throw new SecurityException("no package belongs to uid " + uid);
            }
            if (packages.length > 1) {
                throw new IllegalStateException(
                        "multiple packages share uid " + uid + "; set RISH_APPLICATION_ID");
            }
            return packages[0];
        }
        if (packages != null) {
            for (String candidate : packages) {
                if (requested.equals(candidate)) {
                    return requested;
                }
            }
        }
        throw new SecurityException("RISH_APPLICATION_ID does not belong to uid " + uid);
    }

    private static void loadEmbeddedNativeLibrary(Context callerContext) throws Exception {
        File archiveFile = findRishArchiveFile();
        if (archiveFile == null) {
            throw new IllegalStateException("unable to locate rish_shizuku.dex archive");
        }
        byte[] libraryBytes;
        try (ZipFile zip = new ZipFile(archiveFile)) {
            ZipEntry entry = findMatchingAbiEntry(zip);
            if (entry == null) {
                throw new IllegalStateException("no embedded " + NATIVE_LIB_NAME
                        + " matches supported ABIs");
            }
            libraryBytes = readZipEntry(zip, entry);
        }
        String hash = sha256HexPrefix(libraryBytes, 32);
        File targetDir = new File(callerContext.getCodeCacheDir(), "libreluoka-rish/" + hash);
        if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
            throw new IOException("unable to create rish native cache directory: " + targetDir);
        }
        File target = new File(targetDir, NATIVE_LIB_NAME);
        if (!target.isFile() || target.length() != libraryBytes.length) {
            File temporary = File.createTempFile("rish-", ".so.tmp", targetDir);
            try {
                try (FileOutputStream out = new FileOutputStream(temporary)) {
                    out.write(libraryBytes);
                    out.getFD().sync();
                }
                // Android 16/17 W^X enforcement requires dynamically loaded code to be read-only.
                setReadOnlyOwner(temporary);
                if (!temporary.renameTo(target)) {
                    if (!target.isFile() || target.length() != libraryBytes.length) {
                        throw new IOException("failed to publish extracted native library: " + target);
                    }
                }
            } finally {
                if (temporary.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    temporary.delete();
                }
            }
        }
        setReadOnlyOwner(target);
        System.load(target.getAbsolutePath());
    }

    private static void setReadOnlyOwner(File file) {
        try {
            Os.chmod(file.getAbsolutePath(), 0400);
        } catch (Throwable ignored) {
        }
        //noinspection ResultOfMethodCallIgnored
        file.setWritable(false);
        //noinspection ResultOfMethodCallIgnored
        file.setReadable(true, true);
    }

    private static File findRishArchiveFile() {
        String classpath = System.getenv("CLASSPATH");
        if (classpath != null && !classpath.isEmpty()) {
            for (String entry : classpath.split(File.pathSeparator)) {
                if (entry == null || entry.isEmpty()) continue;
                File candidate = new File(entry);
                if (candidate.isFile() && isZipWithEmbeddedLib(candidate)) {
                    return candidate;
                }
            }
        }
        try {
            CodeSource source = RishMain.class.getProtectionDomain().getCodeSource();
            URL location = source != null ? source.getLocation() : null;
            if (location != null && "file".equals(location.getProtocol())) {
                File candidate = new File(location.toURI());
                if (candidate.isFile() && isZipWithEmbeddedLib(candidate)) {
                    return candidate;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isZipWithEmbeddedLib(File file) {
        try (ZipFile zip = new ZipFile(file)) {
            return findMatchingAbiEntry(zip) != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static ZipEntry findMatchingAbiEntry(ZipFile zip) {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null) return null;
        for (String abi : abis) {
            if (abi == null || abi.isEmpty()) continue;
            ZipEntry entry = zip.getEntry("lib/" + abi + "/" + NATIVE_LIB_NAME);
            if (entry != null) {
                return entry;
            }
        }
        return null;
    }

    private static byte[] readZipEntry(ZipFile zip, ZipEntry entry) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] chunk = new byte[8192];
            int count;
            while ((count = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, count);
            }
        }
        return buffer.toByteArray();
    }

    private static String sha256HexPrefix(byte[] bytes, int hexChars) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder(Math.min(hexChars, digest.length * 2));
        for (byte value : digest) {
            if (out.length() >= hexChars) break;
            out.append(String.format("%02x", value & 0xff));
        }
        return out.toString();
    }

    private static final class Api31 {
        private Api31() {}

        static Bundle call(Object provider, int callingUid, String packageName,
                String authority, String method, String arg, Bundle extras) throws Exception {
            android.content.AttributionSource attribution =
                    new android.content.AttributionSource.Builder(callingUid)
                            .setPackageName(packageName)
                            .build();
            Method call = provider.getClass().getMethod("call",
                    android.content.AttributionSource.class, String.class,
                    String.class, String.class, Bundle.class);
            return (Bundle) call.invoke(provider, attribution, authority, method, arg, extras);
        }
    }

    private static final class Api33 {
        private Api33() {}

        static <T extends Parcelable> T getParcelable(Bundle bundle, String key, Class<T> clazz) {
            return bundle.getParcelable(key, clazz);
        }
    }

    private static <T extends Parcelable> T getParcelable(
            Bundle bundle, String key, Class<T> clazz) {
        if (bundle == null) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            return Api33.getParcelable(bundle, key, clazz);
        }
        return getParcelableLegacy(bundle, key, clazz);
    }

    @SuppressWarnings("deprecation")
    private static <T extends Parcelable> T getParcelableLegacy(
            Bundle bundle, String key, Class<T> clazz) {
        Parcelable value = bundle.getParcelable(key);
        return clazz.isInstance(value) ? clazz.cast(value) : null;
    }

    private static Object asActivityManager(IBinder amBinder) throws Exception {
        try {
            Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, amBinder);
        } catch (ClassNotFoundException | NoSuchMethodException legacy) {
            Class<?> amNative = Class.forName("android.app.ActivityManagerNative");
            return amNative.getMethod("asInterface", IBinder.class).invoke(null, amBinder);
        }
    }

    private static Bundle callProviderCompat(Object provider, String packageName,
            String authority, String method, String arg, Bundle extras) throws Exception {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                return Api31.call(provider, Process.myUid(), packageName,
                        authority, method, arg, extras);
            } catch (NoSuchMethodException unavailable) {
                // Fall through to older signatures.
            }
        }
        try {
            Method call30 = provider.getClass().getMethod("call",
                    String.class, String.class, String.class,
                    String.class, String.class, Bundle.class);
            return (Bundle) call30.invoke(provider, packageName, null, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException unavailable) {
            // Fall through.
        }
        try {
            Method call29 = provider.getClass().getMethod("call",
                    String.class, String.class, String.class, String.class, Bundle.class);
            return (Bundle) call29.invoke(provider, packageName, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException unavailable) {
            // Fall through.
        }
        Method callLegacy = provider.getClass().getMethod("call",
                String.class, String.class, String.class, Bundle.class);
        return (Bundle) callLegacy.invoke(provider, authority, method, arg, extras);
    }

    private static IBinder acquireServer(Context context, String packageName) throws Exception {
        Bundle result = callRishProviderExternal(packageName);
        if (result == null) {
            try {
                result = context.getContentResolver().call(
                        RISH_PROVIDER_URI, METHOD_GET_BINDER, null, new Bundle());
                if (result == null) {
                    throw new RemoteException("Luoka server is not running");
                }
            } catch (SecurityException ignored) {
                // Standalone untrusted_app app_process has no registered IApplicationThread in AMS
                // and lacks ACCESS_CONTENT_PROVIDERS_EXTERNALLY; fall back to the tokenless
                // binder-request broadcast (authorization still runs via attachApplication).
                return acquireServerViaBroadcast(context);
            }
        }
        result.setClassLoader(BinderContainer.class.getClassLoader());
        BinderContainer container = getParcelable(result, EXTRA_BINDER, BinderContainer.class);
        if (container == null || container.binder == null || !container.binder.pingBinder()) {
            throw new RemoteException("Luoka provider returned no live server binder");
        }
        return container.binder;
    }

    private static IBinder acquireServerViaBroadcast(Context context) throws Exception {
        BinderCallback callback = new BinderCallback();
        Bundle callbackBundle = new Bundle();
        callbackBundle.putBinder(EXTRA_CALLBACK_BINDER, callback);
        Intent intent = new Intent(ACTION_REQUEST_BINDER)
                .setPackage(MANAGER_PACKAGE)
                .putExtra(EXTRA_CALLBACK_BUNDLE, callbackBundle);
        context.sendBroadcast(intent);
        if (!callback.completed.await(5, TimeUnit.SECONDS)) {
            throw new RemoteException("Luoka binder request timed out");
        }
        if (callback.malformed) {
            throw new RemoteException("malformed binder callback");
        }
        IBinder server = callback.server;
        if (server == null || !server.pingBinder()) {
            throw new RemoteException("Luoka server is not running");
        }
        return server;
    }

    /**
     * Calls RishProvider through IActivityManager.getContentProviderExternal when running
     * as a standalone app_process (shell/root have no registered IApplicationThread in AMS).
     * Returns null if external access is denied so registered app processes can fall back to
     * ContentResolver.call().
     */
    private static Bundle callRishProviderExternal(String packageName) throws Exception {
        Object activityManager = null;
        IBinder token = new Binder();
        int userId = Process.myUid() / 100000;
        boolean acquired = false;
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            IBinder amBinder = (IBinder) serviceManager.getMethod("getService", String.class)
                    .invoke(null, "activity");
            if (amBinder == null) {
                return null;
            }
            activityManager = asActivityManager(amBinder);
            Object holder;
            try {
                Method getExternal = activityManager.getClass().getMethod(
                        "getContentProviderExternal",
                        String.class, int.class, IBinder.class, String.class);
                holder = getExternal.invoke(
                        activityManager, RISH_PROVIDER_AUTHORITY, userId, token, packageName);
            } catch (NoSuchMethodException legacy) {
                Method getExternal = activityManager.getClass().getMethod(
                        "getContentProviderExternal",
                        String.class, int.class, IBinder.class);
                holder = getExternal.invoke(
                        activityManager, RISH_PROVIDER_AUTHORITY, userId, token);
            }
            if (holder == null) {
                return null;
            }
            acquired = true;
            Object provider = holder.getClass().getField("provider").get(holder);
            if (provider == null) {
                return null;
            }
            Bundle response = callProviderCompat(provider, packageName,
                    RISH_PROVIDER_AUTHORITY, METHOD_GET_BINDER, null, new Bundle());
            if (response == null) {
                throw new RemoteException("Luoka server is not running");
            }
            return response;
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof SecurityException) {
                return null;
            }
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw wrapped;
        } catch (SecurityException ignored) {
            return null;
        } finally {
            if (acquired && activityManager != null) {
                try {
                    if (userId != 0) {
                        try {
                            Method removeAsUser = activityManager.getClass().getMethod(
                                    "removeContentProviderExternalAsUser",
                                    String.class, IBinder.class, int.class);
                            removeAsUser.invoke(activityManager,
                                    RISH_PROVIDER_AUTHORITY, token, userId);
                            return null;
                        } catch (NoSuchMethodException unavailable) {
                            // Fall through.
                        }
                    }
                    Method remove = activityManager.getClass().getMethod(
                            "removeContentProviderExternal", String.class, IBinder.class);
                    remove.invoke(activityManager, RISH_PROVIDER_AUTHORITY, token);
                } catch (NoSuchMethodException legacy) {
                    try {
                        Method remove = activityManager.getClass().getMethod(
                                "removeContentProviderExternal", String.class, int.class);
                        remove.invoke(activityManager, RISH_PROVIDER_AUTHORITY, Process.myUid());
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean ensureClientPermission(IBinder server, String packageName)
            throws Exception {
        ApplicationCallback callback = new ApplicationCallback();
        attachApplication(server, callback, packageName);
        if (!callback.bound.await(10, TimeUnit.SECONDS)) {
            throw new RemoteException("attachApplication timed out");
        }
        if (checkSelfPermission(server)) {
            return true;
        }
        if (callback.shouldShowRationale || shouldShowRequestPermissionRationale(server)) {
            System.err.println("rish: permission denied for " + packageName
                    + "; grant access in Luoka manager");
            return false;
        }
        requestPermission(server, 0);
        if (!callback.permissionResult.await(60, TimeUnit.SECONDS)) {
            System.err.println("rish: permission request timed out");
            return false;
        }
        if (!callback.permissionAllowed) {
            System.err.println("rish: permission denied for " + packageName);
            return false;
        }
        return true;
    }

    private static void attachApplication(IBinder server, ApplicationCallback callback,
            String packageName) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            Bundle args = new Bundle();
            args.putString(KEY_ATTACH_PACKAGE_NAME, packageName);
            args.putInt(KEY_ATTACH_API_VERSION, SERVER_API_VERSION);
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeStrongBinder(callback);
            data.writeInt(1);
            args.writeToParcel(data, 0);
            if (!server.transact(CODE_ATTACH_APPLICATION, data, reply, 0)) {
                throw new RemoteException("server does not support attachApplication");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean checkSelfPermission(IBinder server) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            if (!server.transact(CODE_CHECK_SELF_PERMISSION, data, reply, 0)) {
                throw new RemoteException("server does not support checkSelfPermission");
            }
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean shouldShowRequestPermissionRationale(IBinder server)
            throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            if (!server.transact(CODE_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void requestPermission(IBinder server, int requestCode) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeInt(requestCode);
            if (!server.transact(CODE_REQUEST_PERMISSION, data, reply, 0)) {
                throw new RemoteException("server does not support requestPermission");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void create(IBinder server, StreamCallback streams, int tty, String[] arguments,
            String[] environment, String directory) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeByte((byte) tty);
            data.writeInt(STREAM_TRANSPORT_MAGIC);
            data.writeStrongBinder(streams);
            data.writeStringArray(arguments);
            data.writeStringArray(environment);
            data.writeString(directory);
            if (!server.transact(CREATE, data, reply, 0)) {
                throw new RemoteException("server does not support rish create");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void startInputPump(IBinder server, AtomicReference<Throwable> failure) {
        Thread input = new Thread(() -> {
            FileInputStream stream = new FileInputStream(FileDescriptor.in);
            byte[] buffer = new byte[STREAM_MAX_CHUNK];
            try {
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (count != 0) writeStdin(server, buffer, count);
                }
                closeStdin(server);
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, "libreluoka-rish-stdin");
        input.setDaemon(true);
        input.start();
    }

    private static void writeStdin(IBinder server, byte[] value, int count) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeByteArray(value, 0, count);
            if (!server.transact(WRITE_STDIN, data, reply, 0)) {
                throw new RemoteException("server does not support rish input");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void closeStdin(IBinder server) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            if (!server.transact(CLOSE_STDIN, data, reply, 0)) {
                throw new RemoteException("server does not support rish input close");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void resize(IBinder server, long size) throws Exception {
        if (size < 0) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            data.writeLong(size);
            if (!server.transact(RESIZE, data, reply, 0)) {
                throw new RemoteException("server does not support rish resize");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static int exitCode(IBinder server) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE_DESCRIPTOR);
            if (!server.transact(EXIT_CODE, data, reply, 0)) {
                throw new RemoteException("server does not support rish exit status");
            }
            reply.readException();
            return reply.readInt();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String[] environment() {
        ArrayList<String> values = new ArrayList<>();
        for (Map.Entry<String, String> item : System.getenv().entrySet()) {
            String key = item.getKey();
            if ("CLASSPATH".equals(key) || "RISH_PRESERVE_ENV".equals(key)) {
                continue;
            }
            values.add(key + "=" + item.getValue());
        }
        values.add("RISH_PRESERVE_ENV=1");
        return values.toArray(new String[0]);
    }

    private static String workingDirectory() {
        try {
            String path = new File(".").getCanonicalPath();
            return path.startsWith("/") ? path : "/";
        } catch (Exception ignored) {
            return "/";
        }
    }

    private static String describe(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) current = current.getCause();
        String message = current.getMessage();
        return current.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    private static final class BinderCallback extends Binder {
        final CountDownLatch completed = new CountDownLatch(1);
        volatile IBinder server;
        volatile boolean malformed;

        BinderCallback() {
            attachInterface(null, BINDER_CALLBACK_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != CODE_BINDER_RESULT) {
                return super.onTransact(code, data, reply, flags);
            }
            try {
                data.enforceInterface(BINDER_CALLBACK_DESCRIPTOR);
                server = data.readStrongBinder();
                if (data.dataAvail() != 0) {
                    malformed = true;
                    server = null;
                }
                return true;
            } finally {
                completed.countDown();
            }
        }
    }

    private static final class ApplicationCallback extends Binder {
        final CountDownLatch bound = new CountDownLatch(1);
        final CountDownLatch permissionResult = new CountDownLatch(1);
        volatile boolean permissionGranted;
        volatile boolean shouldShowRationale;
        volatile boolean permissionAllowed;

        ApplicationCallback() {
            attachInterface(null, APPLICATION_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == CODE_BIND_APPLICATION) {
                try {
                    data.enforceInterface(APPLICATION_DESCRIPTOR);
                    if (data.readInt() == 1) {
                        Bundle bundle = data.readBundle(getClass().getClassLoader());
                        if (bundle != null) {
                            permissionGranted = bundle.getBoolean(KEY_ATTACH_REPLY_GRANTED, false);
                            shouldShowRationale = bundle.getBoolean(
                                    KEY_ATTACH_REPLY_RATIONALE, false);
                        }
                    }
                    return true;
                } finally {
                    bound.countDown();
                }
            }
            if (code == CODE_DISPATCH_REQUEST_PERMISSION_RESULT) {
                try {
                    data.enforceInterface(APPLICATION_DESCRIPTOR);
                    data.readInt(); // requestCode
                    if (data.readInt() == 1) {
                        Bundle bundle = data.readBundle(getClass().getClassLoader());
                        if (bundle != null) {
                            permissionAllowed = bundle.getBoolean(
                                    KEY_PERMISSION_REPLY_ALLOWED, false);
                        }
                    }
                    return true;
                } finally {
                    permissionResult.countDown();
                }
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    private static final class StreamCallback extends Binder {
        StreamCallback() {
            attachInterface(null, STREAM_CALLBACK_DESCRIPTOR);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != STREAM_STDOUT && code != STREAM_STDERR
                    && code != STREAM_STDOUT_CLOSE && code != STREAM_STDERR_CLOSE) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(STREAM_CALLBACK_DESCRIPTOR);
            if (code == STREAM_STDOUT_CLOSE || code == STREAM_STDERR_CLOSE) {
                if (data.dataAvail() != 0) {
                    throw new IllegalArgumentException("trailing rish stream close data");
                }
                if (reply != null) reply.writeNoException();
                return true;
            }
            byte[] value = data.createByteArray();
            if (value == null || value.length == 0 || value.length > STREAM_MAX_CHUNK
                    || data.dataAvail() != 0) {
                throw new IllegalArgumentException("invalid rish output chunk");
            }
            if (code == STREAM_STDOUT) {
                System.out.write(value, 0, value.length);
                System.out.flush();
            } else {
                System.err.write(value, 0, value.length);
                System.err.flush();
            }
            if (reply != null) reply.writeNoException();
            return true;
        }
    }

    private RishMain() {}
}
