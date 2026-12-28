package io.github.libreluoka.server;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class ScriptRpcDispatcherTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void checkConversions() throws Exception {
        for (String token : List.of("9223372036854775808", "-9223372036854775809")) {
            try { ScriptRpcJson.parse(token); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
        }
        check(ScriptRpcJson.parse("9223372036854775807").equals(Long.MAX_VALUE));
        check(ScriptRpcDispatcher.carrierValue("time_ms_long", 60000L).equals(60000L));
        check(ScriptRpcDispatcher.carrierValue("ratio_double", 2L).equals(2.0));
        check(((String[]) ScriptRpcDispatcher.carrierValue("names_string_array", List.of())).length == 0);
        check(((int[]) ScriptRpcDispatcher.carrierValue("ids_int_array", List.of(42L)))[0] == 42);
        check(ScriptRpcDispatcher.carrierValue("id", Map.of("__type__", "int", "value", 3L)).equals(3));
        check(ScriptRpcDispatcher.carrierValue("id", Map.of("__type__", "long", "value", 3L)).equals(3L));
        for (String key : List.of("mixed", "names_string_array", "ids_int_array")) {
            try { ScriptRpcDispatcher.carrierValue(key, List.of("x", 1L)); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
        }
        check(ScriptRpcDispatcher.invoke(Math.class, null, "max", new Object[]{9007199254740993L, 0L})
                .equals(9007199254740993L));
        try {
            ScriptRpcDispatcher.invoke(String.class, null, "valueOf", new Object[]{null});
            throw new AssertionError();
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().startsWith("Ambiguous overload for "));
        }
    }

    private static void checkOutput() throws IOException {
        for (String ending : List.of("", "\n", "\r\n"))
            check(ScriptRpcDispatcher.stripLineEnding("abc  " + ending).equals("abc  "));
        check(ScriptRpcDispatcher.stripLineEnding("abc\n\n").equals("abc\n"));
        for (String flag : List.of("--user", "--lineage", "--cmddesc")) {
            try {
                ScriptRpcDispatcher.command("settings.put",
                        Map.of("namespace", "system", "key", "test", "value", flag));
                throw new AssertionError();
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().equals("Unsupported settings flag token in value"));
            }
        }
        try {
            ScriptRpcDispatcher.command("input.text", Map.of("value", "a%sb"));
            throw new AssertionError();
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().equals("input.text does not support literal '%s'"));
        }
        String root = "<hierarchy rotation=\"0\"><node/></hierarchy>";
        String xml = "<?xml version=\"1.0\"?>" + root;
        check(ScriptRpcDispatcher.hierarchy("prefix\n" + xml +
                "\nUI hierchary dumped to: /dev/stdout", "").equals(xml));
        check(ScriptRpcDispatcher.hierarchy(root, "").equals(root));
        for (String invalid : List.of("", "<hierarchy>", "</hierarchy>", "<hierarchyX></hierarchy>",
                "<hierarchy><node></hierarchy>", xml)) {
            try {
                ScriptRpcDispatcher.hierarchy(invalid, invalid.equals(xml) ? "ERROR" : "");
                throw new AssertionError();
            } catch (IOException expected) { }
        }
        var large = new ScriptRpcDispatcher((method, payload, command, timeout, handles) -> "x".repeat(131072));
        check(large.dispatch("input.dump_ui", "{}").contains("Response too large"));
    }

    private static void checkTimeout() throws InterruptedException {
        CountDownLatch interrupted = new CountDownLatch(1);
        var slow = new ScriptRpcDispatcher((method, payload, command, timeout, handles) -> {
            try {
                Thread.sleep(5000);
                return null;
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
        });
        check(slow.dispatch("java.invoke", "{\"timeout_ms\":250}").contains("Script RPC timed out"));
        check(interrupted.await(2, TimeUnit.SECONDS));
    }

    public static void main(String[] args) throws Exception {
        checkTimeout();
        checkConversions();
        checkOutput();
        var dispatcher = new ScriptRpcDispatcher((method, payload, command, timeout, handles) -> {
            check(timeout == 30000);
            check(command.equals(List.of("/system/bin/settings", "put", "global", "key", "a; echo 1")));
            return null;
        });
        String request = "{\"namespace\":\"global\",\"key\":\"key\",\"value\":\"a; echo 1\",\"timeout_ms\":60000}";
        check(dispatcher.dispatch("settings.put", request).equals("{\"ok\":true,\"result\":null}"));
        check(dispatcher.dispatch("settings.put", request.replace("global", "bad")).contains("Invalid namespace"));
        check(dispatcher.dispatch("input.tap", "{\"x\":1e400,\"y\":2}").contains("error"));
        check(dispatcher.dispatch("input.tap", "{\"x\":\"1;echo\",\"y\":2}").contains("error"));
        check(dispatcher.dispatch("unknown", "{}").contains("error"));
        check(ScriptRpcDispatcher.command("input.text", Map.of("value", "$(id)")).get(2).equals("$(id)"));
        var table = new ScriptRpcDispatcher.Handles();
        Object first = ((Map<?, ?>) table.store(new Object())).get("handle");
        Object second = ((Map<?, ?>) table.store(new Object())).get("handle");
        for (int i = 0; i < 254; i++) table.store(new Object());
        table.get(first);
        table.store(new Object());
        table.get(first);
        table.release(first);
        for (Object id : List.of(first, second)) {
            try { table.get(id); throw new AssertionError(); }
            catch (IllegalArgumentException expected) { }
        }
        Object data = List.of("你好\n\"\\", true, -1L, 2.5, Map.of("k", List.of()));
        check(data.equals(ScriptRpcJson.parse(ScriptRpcJson.encode(data))));
        for (String invalid : List.of("01", "[1,]", "{}", "null", "{\"x\":1,\"x\":2}"))
            check(dispatcher.dispatch("settings.put", invalid).contains("error"));
        var wrapped = new ScriptRpcDispatcher((method, payload, command, timeout, handles) -> {
            throw new java.lang.reflect.InvocationTargetException(new SecurityException("denied"));
        });
        String wrappedErr = wrapped.dispatch("java.invoke", "{}");
        check(wrappedErr.contains("SecurityException: denied"));
        System.out.println("ScriptRpcDispatcherTest passed");
    }
}
