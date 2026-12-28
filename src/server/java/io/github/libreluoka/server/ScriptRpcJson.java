package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

final class ScriptRpcJson {
    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?(?:[eE][+-]?[0-9]+)?");
    private final String text;
    private int pos;

    private ScriptRpcJson(String text) { this.text = text; }

    static Object parse(String text) {
        ScriptRpcJson reader = new ScriptRpcJson(text);
        Object value = reader.value(0);
        reader.space();
        if (reader.pos != text.length()) throw reader.invalid();
        return value;
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid JSON at " + pos);
    }

    private void space() {
        while (pos < text.length() && " \t\r\n".indexOf(text.charAt(pos)) >= 0) pos++;
    }

    private boolean take(char c) {
        space();
        if (pos == text.length() || text.charAt(pos) != c) return false;
        pos++;
        return true;
    }

    private Object value(int depth) {
        if (depth > 48) throw invalid();
        if (take('{')) {
            Map<String, Object> map = new LinkedHashMap<>();
            if (!take('}')) {
                do {
                    String key = string();
                    if (!take(':') || map.containsKey(key)) throw invalid();
                    map.put(key, value(depth + 1));
                } while (take(','));
                if (!take('}')) throw invalid();
            }
            return map;
        }
        if (take('[')) {
            ArrayList<Object> list = new ArrayList<>();
            if (!take(']')) {
                do { list.add(value(depth + 1)); } while (take(','));
                if (!take(']')) throw invalid();
            }
            return list;
        }
        if (pos == text.length()) throw invalid();
        if (text.charAt(pos) == '"') return string();
        for (String literal : new String[]{"true", "false", "null"}) {
            if (text.startsWith(literal, pos)) {
                pos += literal.length();
                return literal.equals("null") ? null : Boolean.valueOf(literal);
            }
        }
        var match = NUMBER.matcher(text).region(pos, text.length());
        if (!match.lookingAt()) throw invalid();
        pos = match.end();
        String token = match.group();
        if (token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0) {
            try { return Long.valueOf(token); }
            catch (NumberFormatException e) { throw invalid(); }
        }
        double number = Double.parseDouble(token);
        if (!Double.isFinite(number)) throw invalid();
        return number;
    }

    private String string() {
        if (!take('"')) throw invalid();
        StringBuilder out = new StringBuilder();
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') return out.toString();
            if (c < 32) throw invalid();
            if (c == '\\') {
                if (pos == text.length()) throw invalid();
                char escape = text.charAt(pos++);
                if (escape == 'u') {
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        if (pos == text.length()) throw invalid();
                        int digit = Character.digit(text.charAt(pos++), 16);
                        if (digit < 0) throw invalid();
                        code = code * 16 + digit;
                    }
                    c = (char) code;
                } else {
                    int index = "\"\\/bfnrt".indexOf(escape);
                    if (index < 0) throw invalid();
                    c = "\"\\/\b\f\n\r\t".charAt(index);
                }
            }
            out.append(c);
        }
        throw invalid();
    }

    static String encode(Object value) {
        StringBuilder out = new StringBuilder();
        append(out, value);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value instanceof Map) {
            out.append('{');
            for (var entry : ((Map<?, ?>) value).entrySet()) {
                if (out.charAt(out.length() - 1) != '{') out.append(',');
                append(out, (String) entry.getKey());
                out.append(':');
                append(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Iterable) {
            out.append('[');
            for (Object item : (Iterable<?>) value) {
                if (out.charAt(out.length() - 1) != '[') out.append(',');
                append(out, item);
            }
            out.append(']');
        } else if (value instanceof String) {
            out.append('"');
            for (char c : ((String) value).toCharArray()) {
                if (c == '"' || c == '\\') out.append('\\');
                if (c < 32 || Character.isSurrogate(c)) {
                    out.append("\\u").append(Integer.toHexString(65536 + c), 1, 5);
                } else out.append(c);
            }
            out.append('"');
        } else if (value == null || value instanceof Boolean ||
                value instanceof Number && Double.isFinite(((Number) value).doubleValue())) {
            out.append(value);
        } else throw new IllegalArgumentException("Unsupported JSON value");
    }
}
