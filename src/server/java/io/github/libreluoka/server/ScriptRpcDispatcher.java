package io.github.libreluoka.server;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class ScriptRpcDispatcher {
    interface Backend {
        Object execute(String method, Map<String, Object> args, List<String> command,
                       int timeout, Handles handles) throws Exception;
    }

    static final class Handles {
        private final LinkedHashMap<String, Object> objects = new LinkedHashMap<>(256, 0.75f, true);

        synchronized Object store(Object value) {
            if (value == null || value instanceof Number || value instanceof Boolean ||
                    value instanceof String) return value;
            if (value instanceof Character) return value.toString();
            String id = UUID.randomUUID().toString();
            objects.put(id, value);
            if (objects.size() > 256) objects.remove(objects.keySet().iterator().next());
            return Collections.singletonMap("handle", id);
        }

        synchronized Object get(Object id) {
            Object value = objects.get(id);
            if (value == null) throw new IllegalArgumentException("Invalid or expired handle");
            return value;
        }

        synchronized void release(Object id) { objects.remove(id); }
    }

    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            0, 4, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "ScriptRpc");
                thread.setDaemon(true);
                return thread;
            });

    private final Backend backend;
    private final Handles handles = new Handles();

    ScriptRpcDispatcher(Backend backend) { this.backend = backend; }

    static String string(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (!(value instanceof String) || ((String) value).indexOf(0) >= 0)
            throw new IllegalArgumentException("Invalid " + key);
        return (String) value;
    }

    static int integer(Object value) {
        if (!(value instanceof Long)) throw new IllegalArgumentException("Expected integer");
        return Math.toIntExact((Long) value);
    }

    static String hierarchy(String out, String err) throws IOException {
        if (!err.trim().isEmpty()) throw new IOException("UI dump failed: " + err);
        int root = out.indexOf("<hierarchy");
        int end = out.indexOf("</hierarchy>", root);
        int open = out.indexOf('>', root);
        if (root < 0 || open < 0 || open >= end || out.charAt(open - 1) == '/'
                || (open != root + 10 && !Character.isWhitespace(out.charAt(root + 10))))
            throw new IOException("Incomplete UI hierarchy");
        int declaration = out.lastIndexOf("<?xml", root);
        String xml = out.substring(declaration < 0 ? root : declaration, end + "</hierarchy>".length());
        if (xml.contains("<!DOCTYPE")) throw new IOException("Unexpected UI document type");
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            trySetFeature(factory, "http://apache.org/xml/features/disallow-doctype-decl", true);
            trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            factory.newSAXParser().parse(
                    new InputSource(new StringReader(xml)), new DefaultHandler());
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException("Invalid UI hierarchy", e);
        }
        return xml;
    }

    private static void trySetFeature(SAXParserFactory factory, String name, boolean value) {
        try {
            factory.setFeature(name, value);
        } catch (ParserConfigurationException | SAXException ignored) {
            // Parser implementation may not support this optional hardening feature.
        }
    }

    static Object carrierValue(String key, Object value) {
        String type = "";
        if (value instanceof Map) {
            Map<?, ?> typed = (Map<?, ?>) value;
            Object tag = typed.get("__type__");
            if (!(tag instanceof String) || ((String) tag).isEmpty())
                throw new IllegalArgumentException("Missing override type");
            type = (String) tag;
            value = typed.get("value");
        } else {
            for (String suffix : Arrays.asList("long", "double", "int", "string_array", "int_array"))
                if (key.endsWith("_" + suffix)) type = suffix;
        }
        if (type.isEmpty()) {
            if (value instanceof Boolean || value instanceof String || value instanceof Double) return value;
            if (value instanceof Long) {
                long n = (Long) value;
                if ((int) n == n) return (int) n;
                return n;
            }
            if (value instanceof List) {
                List<?> list = (List<?>) value;
                type = !list.isEmpty() && list.get(0) instanceof String ? "string_array" : "int_array";
            }
        }
        if (type.equals("long") && value instanceof Long) return value;
        if (type.equals("int")) return integer(value);
        if (type.equals("double") && value instanceof Number) return ((Number) value).doubleValue();
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            if (type.equals("int_array")) return list.stream().mapToInt(ScriptRpcDispatcher::integer).toArray();
            if (type.equals("string_array") && list.stream().allMatch(String.class::isInstance))
                return list.toArray(new String[0]);
        }
        throw new IllegalArgumentException("Invalid override: " + key);
    }

    private static int match(Class<?> parameter, Object[] args, int i) {
        Object value = args[i];
        if (value == null) {
            if (parameter.isPrimitive()) return -1;
            // A lone null cannot identify an overload. With other arguments prefer Object.
            return args.length > 1 && parameter == Object.class ? 1 : 0;
        }
        if (parameter == value.getClass() || (value instanceof Long && parameter == long.class)
                || (value instanceof Boolean && parameter == boolean.class)
                || (value instanceof Double && parameter == double.class)
                || (value instanceof Integer && parameter == int.class)) return 5;
        if (value instanceof Long && (parameter == int.class || parameter == Integer.class)) {
            long n = (Long) value;
            if ((int) n != n) return -1;
            args[i] = (int) n;
            return 4;
        }
        if (value instanceof Number) {
            Number n = (Number) value;
            if (parameter == double.class || parameter == Double.class) {
                args[i] = n.doubleValue();
                return 3;
            }
            if (parameter == float.class || parameter == Float.class) {
                args[i] = n.floatValue();
                return 2;
            }
        }
        return parameter.isInstance(value) ? 1 : -1;
    }

    static Object invoke(Class<?> type, Object target, String name, Object[] args) throws Exception {
        Method best = null;
        Object[] values = null;
        int highest = -1;
        boolean tied = false;
        candidates:
        for (Method method : type.getMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if (method.isBridge() || !method.getName().equals(name) || params.length != args.length
                    || (target == null) != Modifier.isStatic(method.getModifiers())) continue;
            Object[] converted = args.clone();
            int score = 0;
            for (int i = 0; i < args.length; i++) {
                int rank = match(params[i], converted, i);
                if (rank < 0) continue candidates;
                score += rank;
            }
            if (score > highest) {
                highest = score;
                best = method;
                values = converted;
                tied = false;
            } else if (score == highest) tied = true;
        }
        if (best == null) throw new NoSuchMethodException(type.getName() + "." + name);
        if (tied) throw new IllegalArgumentException("Ambiguous overload for " + type.getName() + "." + name);
        return best.invoke(target, values);
    }

    private static String coordinate(Object value) {
        if (!(value instanceof Number) || !Float.isFinite(((Number) value).floatValue()))
            throw new IllegalArgumentException("Invalid coordinate");
        return value.toString();
    }

    static String stripLineEnding(String output) {
        if (output.endsWith("\r\n")) return output.substring(0, output.length() - 2);
        return output.endsWith("\n") ? output.substring(0, output.length() - 1) : output;
    }

    private static final Set<String> VALID_NAMESPACES =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList("system", "secure", "global")));
    private static final Set<String> FORBIDDEN_SETTINGS_VALUES =
            Collections.unmodifiableSet(new HashSet<>(Arrays.asList("--user", "--lineage", "--cmddesc")));

    static List<String> command(String method, Map<String, Object> a) {
        String input = "/system/bin/input";
        String settings = "/system/bin/settings";
        switch (method) {
            case "shell.run": return Arrays.asList("/system/bin/sh", "-c", string(a, "cmd"));
            case "settings.get":
            case "settings.put":
                String ns = string(a, "namespace");
                if (!VALID_NAMESPACES.contains(ns))
                    throw new IllegalArgumentException("Invalid namespace");
                String key = string(a, "key");
                if (key.isEmpty() || key.startsWith("-")) throw new IllegalArgumentException("Invalid key");
                if (method.equals("settings.get")) return Arrays.asList(settings, "get", ns, key);
                String value = string(a, "value");
                if (FORBIDDEN_SETTINGS_VALUES.contains(value))
                    throw new IllegalArgumentException("Unsupported settings flag token in value");
                return Arrays.asList(settings, "put", ns, key, value);
            case "input.tap": return Arrays.asList(input, "tap", coordinate(a.get("x")), coordinate(a.get("y")));
            case "input.swipe":
                int duration = integer(a.getOrDefault("duration_ms", 300L));
                if (duration < 0 || duration > 30000) throw new IllegalArgumentException("Invalid duration");
                return Arrays.asList(input, "swipe", coordinate(a.get("x1")), coordinate(a.get("y1")),
                        coordinate(a.get("x2")), coordinate(a.get("y2")), String.valueOf(duration));
            case "input.text":
                String text = string(a, "value");
                if (text.contains("%s"))
                    throw new IllegalArgumentException("input.text does not support literal '%s'");
                return Arrays.asList(input, "text", text);
            case "input.key":
                Object code = a.get("keycode");
                String name = code instanceof String ? (String) code : String.valueOf(integer(code));
                if (!name.matches("[A-Za-z0-9_]+")) throw new IllegalArgumentException("Invalid keycode");
                return Arrays.asList(input, "keyevent", name);
            case "input.dump_ui": return Arrays.asList("/system/bin/uiautomator", "dump", "/dev/stdout");
            case "radio.default_data_sub_id": case "radio.active_sub_ids":
            case "radio.override_carrier_config": case "radio.reset_carrier_config":
            case "binder.service": case "java.class": case "java.invoke":
            case "java.field": case "java.release": return Collections.emptyList();
            default: throw new IllegalArgumentException("Unknown RPC method");
        }
    }

    private Object execute(String method, Map<String, Object> args, int timeout) throws Exception {
        List<String> command = command(method, args);
        // ProcessGroup owns command timeouts and must terminate its child before returning.
        if (!command.isEmpty()) return backend.execute(method, args, command, timeout, handles);
        Future<Object> future = WORKERS.submit(() -> backend.execute(method, args, command, timeout, handles));
        try {
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IOException("Script RPC timed out");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    String dispatch(String method, String json) {
        try {
            if (json.length() > 262144) throw new IllegalArgumentException("Request too large");
            Map<String, Object> args = (Map<String, Object>) ScriptRpcJson.parse(json);
            int timeout = Math.max(1, Math.min(30000, integer(args.getOrDefault("timeout_ms", 10000L))));
            Object result = execute(method, args, timeout);
            String encoded = ScriptRpcJson.encode(result);
            if (encoded.length() > 131072) throw new IllegalArgumentException("Response too large");
            return "{\"ok\":true,\"result\":" + encoded + "}";
        } catch (Exception | LinkageError e) {
            Throwable cause = e;
            while (cause.getCause() != null
                    && (cause instanceof java.util.concurrent.ExecutionException
                    || cause instanceof java.lang.reflect.InvocationTargetException)) {
                cause = cause.getCause();
            }
            String message = cause.toString();
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("ok", false);
            error.put("error", message.substring(0, Math.min(4096, message.length())));
            return ScriptRpcJson.encode(error);
        }
    }
}
