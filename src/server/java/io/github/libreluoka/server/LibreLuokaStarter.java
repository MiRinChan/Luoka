package io.github.libreluoka.server;

// Entry point for User Service processes spawned by LibreLuokaHybridServer.
//
// Initializes the target package's Application context for the target user, instantiates
// the requested User Service class, fetches the server Binder from the client's
// ShizukuProvider, and registers the service via attachUserService (code 102).

import android.app.Application;
import android.app.Instrumentation;
import android.content.AttributionSource;
import android.content.Context;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

public class LibreLuokaStarter {
    private static final String TAG = "LibreLuokaStarter";
    private static final String DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String MANAGER_SHIZUKU_AUTHORITY = "moe.shizuku.privileged.api.shizuku";
    private static final int CODE_ATTACH_USER_SERVICE = 102;

    private static void log(String msg) { Log.i(TAG, msg); }

    @SuppressWarnings("deprecation") // app_process has no framework-created main Looper.
    public static void main(String[] args) throws Exception {
        Looper.prepareMainLooper();

        // Parse args
        String token = null, packageName = null, className = null, serverAuthority = null;
        String debugName = null;
        int callingUid = -1;
        int userId = 0;
        for (String arg : args) {
            if (arg.startsWith("--token=")) token = arg.substring(8);
            else if (arg.startsWith("--package=")) packageName = arg.substring(10);
            else if (arg.startsWith("--class=")) className = arg.substring(8);
            else if (arg.startsWith("--uid=")) callingUid = Integer.parseInt(arg.substring(6));
            else if (arg.startsWith("--user-id=")) userId = Integer.parseInt(arg.substring(10));
            else if (arg.startsWith("--server-authority=")) serverAuthority = arg.substring(19);
            else if (arg.startsWith("--debug-name=")) debugName = arg.substring(13);
        }

        log("pid=" + Process.myPid() + " uid=" + Process.myUid()
                + " token=" + token + " package=" + packageName + " class=" + className
                + " userId=" + userId);

        if (token == null || packageName == null || className == null
                || serverAuthority == null || callingUid < 0 || userId < 0) {
            log("FATAL: missing required User Service arguments");
            System.exit(1);
        }
        if (callingUid / 100000 != userId) {
            log("FATAL: uid/user mismatch: uid=" + callingUid + " userId=" + userId);
            System.exit(1);
        }
        // Build the target user's package Application before loading the service
        // class. Its LoadedApk class loader owns the base APK, splits, resources,
        // and package/user identity expected by the API.
        IBinder serviceBinder;
        try {
            setDdmAppName(debugName != null ? debugName : packageName + ":user_service", userId);
            Application application = createPackageApplication(packageName, userId);
            Class<?> serviceClass = application.getClassLoader().loadClass(className);

            // The public API prefers a Context constructor and passes the package
            // Application. A no-arg constructor remains a compatibility fallback.
            Object instance = ServiceConstructor.instantiateWithArgumentOrNoArg(
                    serviceClass, Context.class, application);
            if (instance instanceof IBinder) {
                serviceBinder = (IBinder) instance;
            } else {
                Method onBind = null;
                for (String methodName : new String[]{"onBind", "getService"}) {
                    try {
                        onBind = serviceClass.getMethod(methodName);
                        break;
                    } catch (NoSuchMethodException ignored) {}
                }
                if (onBind != null) {
                    serviceBinder = (IBinder) onBind.invoke(instance);
                } else {
                    log("service class doesn't implement IBinder or onBind/getService, using wrapper");
                    serviceBinder = new Binder();
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "FATAL: could not initialize package Application or service", error);
            System.exit(1);
            return;
        }

        log("service binder -> " + serviceBinder);

        // Get server binder from the client's ShizukuProvider, falling back to the
        // manager's ShizukuProvider when the client authority is absent or unavailable.
        IBinder serverBinder = null;
        if (serverAuthority != null) {
            serverBinder = getServerBinder(serverAuthority, userId);
        }
        if (serverBinder == null && !MANAGER_SHIZUKU_AUTHORITY.equals(serverAuthority)) {
            log("getServerBinder returned null for " + serverAuthority
                    + "; falling back to " + MANAGER_SHIZUKU_AUTHORITY);
            serverBinder = getServerBinder(MANAGER_SHIZUKU_AUTHORITY, userId);
            if (serverBinder == null && userId != 0) {
                serverBinder = getServerBinder(MANAGER_SHIZUKU_AUTHORITY, 0);
            }
        }
        if (serverBinder == null) {
            log("FATAL: could not get server binder from " + serverAuthority);
            System.exit(1);
        }
        log("server binder -> " + serverBinder);

        // Call attachUserService (code 102) with our service binder + token
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(serviceBinder);
            data.writeInt(1); // has Bundle
            Bundle options = new Bundle();
            options.putString("shizuku:user-service-arg-token", token);
            options.writeToParcel(data, 0);
            serverBinder.transact(CODE_ATTACH_USER_SERVICE, data, reply, 0);
            reply.readException();
            log("attachUserService OK");
        } finally {
            data.recycle();
            reply.recycle();
        }

        // Link to server death — exit when server dies
        serverBinder.linkToDeath(new IBinder.DeathRecipient() {
            @Override
            public void binderDied() {
                log("server died, exiting");
                System.exit(0);
            }
        }, 0);

        log("running; Looper.loop()");
        Looper.loop();
    }

    private static Application createPackageApplication(String packageName, int userId)
            throws Exception {
        Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
        Object activityThread = activityThreadClass.getMethod("systemMain").invoke(null);
        Context systemContext = (Context) activityThreadClass
                .getMethod("getSystemContext").invoke(activityThread);
        Context packageContext = (Context) Context.class
                .getMethod("createPackageContextAsUser",
                        String.class, int.class, UserHandle.class)
                .invoke(systemContext, packageName,
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY,
                        userHandleOf(userId));

        Field packageInfoField = findField(packageContext.getClass(), "mPackageInfo");
        Object loadedApk = packageInfoField.get(packageContext);
        Application application = makeApplication(loadedApk);

        Field initialApplication = findField(activityThreadClass, "mInitialApplication");
        initialApplication.set(activityThread, application);
        return application;
    }

    private static void setDdmAppName(String name, int userId) throws Exception {
        Class<?> ddmHandleAppName = Class.forName("android.ddm.DdmHandleAppName");
        Method method = ddmHandleAppName.getDeclaredMethod(
                "setAppName", String.class, int.class);
        method.setAccessible(true);
        method.invoke(null, name, userId);
    }

    private static UserHandle userHandleOf(int userId) throws Exception {
        try {
            Method method = UserHandle.class.getDeclaredMethod("of", int.class);
            method.setAccessible(true);
            return (UserHandle) method.invoke(null, userId);
        } catch (NoSuchMethodException unavailable) {
            java.lang.reflect.Constructor<UserHandle> constructor =
                    UserHandle.class.getDeclaredConstructor(int.class);
            constructor.setAccessible(true);
            return constructor.newInstance(userId);
        }
    }

    private static Application makeApplication(Object loadedApk) throws Exception {
        Method method;
        Object[] arguments;
        try {
            method = loadedApk.getClass().getDeclaredMethod(
                    "makeApplication", boolean.class, Instrumentation.class);
            arguments = new Object[]{true, null};
        } catch (NoSuchMethodException unavailable) {
            method = loadedApk.getClass().getDeclaredMethod(
                    "makeApplicationInner", boolean.class, Instrumentation.class,
                    boolean.class);
            arguments = new Object[]{true, null, false};
        }
        method.setAccessible(true);
        return (Application) method.invoke(loadedApk, arguments);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static Bundle callProvider(Object provider, String authority,
            android.content.AttributionSource attrSource, String method,
            String arg, Bundle extras) throws Exception {
        try {
            java.lang.reflect.Method callMethod = provider.getClass().getMethod("call",
                    android.content.AttributionSource.class, String.class,
                    String.class, String.class, Bundle.class);
            return (Bundle) callMethod.invoke(provider, attrSource, authority,
                    method, arg, extras);
        } catch (NoSuchMethodException e) {
            java.lang.reflect.Method callMethod = provider.getClass().getMethod("call",
                    String.class, String.class, String.class, Bundle.class);
            return (Bundle) callMethod.invoke(provider, authority, method, arg, extras);
        }
    }

    private static IBinder getServerBinder(String authority, int userId) throws Exception {
        log("getServerBinder: authority=" + authority + " userId=" + userId);
        Object iam = null;
        IBinder token = new Binder();
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder activityBinder = (IBinder) sm.getMethod("getService", String.class)
                    .invoke(null, "activity");
            log("getServerBinder: got activity service");
            Class<?> iamClass = Class.forName("android.app.IActivityManager$Stub");
            iam = iamClass.getMethod("asInterface", IBinder.class)
                    .invoke(null, activityBinder);
            Method gcp = iam.getClass().getMethod("getContentProviderExternal",
                    String.class, int.class, IBinder.class, String.class);
            log("getServerBinder: calling getContentProviderExternal with authority="
                    + authority);

            Object holder = gcp.invoke(iam, authority, userId, token, "com.android.shell");
            if (holder == null) {
                log("getServerBinder: holder is null");
                return null;
            }
            log("getServerBinder: holder obtained");
            Object provider = holder.getClass().getField("provider").get(holder);
            if (provider == null) {
                log("getServerBinder: provider field is null");
                return null;
            }
            log("getServerBinder: provider obtained");

            AttributionSource attrSource = new AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            log("getServerBinder: calling getBinder");
            Bundle result = callProvider(provider, authority, attrSource,
                    "getBinder", null, new Bundle());
            if (result == null) {
                log("getServerBinder: getBinder result is null");
                return null;
            }
            log("getServerBinder: getBinder result obtained");
            result.setClassLoader(LibreLuokaStarter.class.getClassLoader());

            moe.shizuku.api.BinderContainer container = result.getParcelable(
                    "moe.shizuku.privileged.api.intent.extra.BINDER",
                    moe.shizuku.api.BinderContainer.class);
            return container == null ? null : container.getBinder();
        } catch (Exception e) {
            log("getServerBinder: exception: " + e.getClass().getName()
                    + ": " + e.getMessage());
            e.printStackTrace();
            return null;
        } finally {
            // Release the content provider reference to avoid leaks.
            if (iam != null) {
                try {
                    Method remove = iam.getClass().getMethod(
                            "removeContentProviderExternal",
                            String.class, IBinder.class);
                    remove.invoke(iam, authority, token);
                } catch (NoSuchMethodException e) {
                    try {
                        Method remove = iam.getClass().getMethod(
                                "removeContentProviderExternal",
                                String.class, int.class);
                        remove.invoke(iam, authority, Process.myUid());
                    } catch (Exception ignore) { }
                } catch (Exception ignore) { }
            }
        }
    }
}
