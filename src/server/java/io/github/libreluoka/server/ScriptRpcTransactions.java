package io.github.libreluoka.server;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PersistableBundle;
import android.telephony.SubscriptionManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

final class ScriptRpcTransactions implements ScriptRpcDispatcher.Backend {
    private static final ScriptRpcDispatcher RPC = new ScriptRpcDispatcher(new ScriptRpcTransactions());

    private static final Semaphore PERMITS = new Semaphore(4);
    static boolean handleScriptRpc(Parcel data, Parcel reply, int flags) {
        if ((flags & IBinder.FLAG_ONEWAY) != 0)
            throw new IllegalArgumentException("Script RPC does not support one-way calls");
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        // Legacy manager transactions also admit the server itself, shell and root.
        if (Binder.getCallingPid() == android.os.Process.myPid()
                || LibreLuokaHybridServer.isShellOrRootUid(Binder.getCallingUid())) {
            throw new SecurityException("Script RPC requires the manager UID");
        }
        if (reply == null) throw new IllegalArgumentException("Script RPC requires a reply");
        String method = data.readString();
        String payload = data.readString();
        AndroidCompat.enforceNoDataAvail(data);
        long token = Binder.clearCallingIdentity();
        try {
            String response;
            if (!PERMITS.tryAcquire()) {
                response = "{\"ok\":false,\"error\":\"Too many concurrent script RPCs\"}";
            } else {
                try {
                    response = RPC.dispatch(method, payload);
                } finally {
                    PERMITS.release();
                }
            }
            reply.writeNoException();
            reply.writeString(response);
            return true;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static final class Capture extends Thread {
        volatile boolean truncated;
        volatile boolean finished;
        final InputStream stream;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Capture(InputStream stream) {
            this.stream = stream;
            setDaemon(true);
            start();
        }

        public void run() {
            byte[] buffer = new byte[8192];
            try (InputStream input = stream) {
                int n;
                while ((n = input.read(buffer)) >= 0) {
                    int count = Math.min(n, 65536 - bytes.size());
                    if (count < n) truncated = true;
                    bytes.write(buffer, 0, count);
                }
                finished = true;
            } catch (IOException ignored) {
                // Timeout closes both pipes.
            }
        }

        String output() throws InterruptedException {
            join(1000);
            if (!finished) truncated = true;
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static Object run(String method, List<String> command, int timeout) throws Exception {
        ProcessGroup group = ProcessGroup.start(command.toArray(new String[0]), null, null);
        Process child = group.process();
        try {
            child.getOutputStream().close();
            Capture stdout = new Capture(child.getInputStream());
            Capture stderr = new Capture(group.stderr());
            if (!ProcessCompat.waitFor(child, timeout, TimeUnit.MILLISECONDS)) {
                throw new IOException("Command timed out");
            }
            int code = child.exitValue();
            String out = stdout.output();
            String err = stderr.output();
            if (method.equals("shell.run")) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("exit_code", code);
                result.put("stdout", out);
                result.put("stderr", err);
                result.put("truncated", stdout.truncated || stderr.truncated);
                return result;
            }
            if (stdout.truncated || stderr.truncated) throw new IOException("Incomplete command output");
            if (code != 0) throw new IOException("Exit " + code + ": " + err);
            if (method.equals("input.dump_ui")) return ScriptRpcDispatcher.hierarchy(out, err);
            return ScriptRpcDispatcher.stripLineEnding(out);
        } finally {
            group.terminate();
        }
    }

    private static IBinder service(String name) throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        if (binder == null) throw new IllegalStateException("Service unavailable: " + name);
        return binder;
    }

    private static PersistableBundle bundle(Map<?, ?> values) {
        PersistableBundle result = new PersistableBundle();
        values.forEach((key, value) -> {
            String k = (String) key;
            Object v = ScriptRpcDispatcher.carrierValue(k, value);
            if (v instanceof Boolean) result.putBoolean(k, (Boolean) v);
            else if (v instanceof String) result.putString(k, (String) v);
            else if (v instanceof Double) result.putDouble(k, (Double) v);
            else if (v instanceof Long) result.putLong(k, (Long) v);
            else if (v instanceof Integer) result.putInt(k, (Integer) v);
            else if (v instanceof String[]) result.putStringArray(k, (String[]) v);
            else result.putIntArray(k, (int[]) v);
        });
        return result;
    }

    private static Object radio(String method, Map<String, Object> args) throws Exception {
        if (method.equals("radio.default_data_sub_id")) return SubscriptionManager.getDefaultDataSubscriptionId();
        if (method.equals("radio.active_sub_ids")) {
            Class<?> type = Class.forName("com.android.internal.telephony.ISub");
            Object subscriptions = Class.forName(type.getName() + "$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, service("isub"));
            int[] ids;
            try {
                ids = (int[]) type.getMethod("getActiveSubIdList", boolean.class)
                        .invoke(subscriptions, false);
            } catch (NoSuchMethodException legacy) {
                ids = (int[]) type.getMethod("getActiveSubIdList").invoke(subscriptions);
            }
            List<Integer> result = new ArrayList<>();
            if (ids != null) for (int id : ids) result.add(id);
            return result;
        }
        int id = ScriptRpcDispatcher.integer(args.get("sub_id"));
        boolean reset = method.equals("radio.reset_carrier_config");
        PersistableBundle config = reset ? null : bundle((Map<?, ?>) args.get("overrides"));
        boolean persistent = reset || (Boolean) args.getOrDefault("persistent", false);
        Class<?> stub = Class.forName("com.android.internal.telephony.ICarrierConfigLoader$Stub");
        Object loader = stub.getMethod("asInterface", IBinder.class).invoke(null, service("carrier_config"));
        try {
            loader.getClass().getMethod("overrideConfig", int.class, PersistableBundle.class, boolean.class)
                    .invoke(loader, id, config, persistent);
        } catch (NoSuchMethodException legacy) {
            loader.getClass().getMethod("overrideConfig", int.class, PersistableBundle.class)
                    .invoke(loader, id, config);
        }
        return null;
    }

    @Override
    public Object execute(String method, Map<String, Object> args, List<String> command,
            int timeout, ScriptRpcDispatcher.Handles handles) throws Exception {
        if (!command.isEmpty()) return run(method, command, timeout);
        if (method.startsWith("radio.")) return radio(method, args);
        if (method.equals("binder.service")) return handles.store(service(ScriptRpcDispatcher.string(args, "name")));
        if (method.equals("java.class"))
            return handles.store(Class.forName(ScriptRpcDispatcher.string(args, "name")));
        Object id = args.get("handle");
        Object object = handles.get(id);
        if (method.equals("java.release")) {
            handles.release(id);
            return null;
        }
        Object target = object instanceof Class ? null : object;
        Class<?> type = target == null ? (Class<?>) object : object.getClass();
        if (method.equals("java.field"))
            return handles.store(type.getField(ScriptRpcDispatcher.string(args, "name")).get(target));
        Object[] values = ((List<?>) args.get("args")).toArray();
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Map) values[i] = handles.get(((Map<?, ?>) values[i]).get("handle"));
        }
        return handles.store(ScriptRpcDispatcher.invoke(type, target, ScriptRpcDispatcher.string(args, "method"), values));
    }
}
