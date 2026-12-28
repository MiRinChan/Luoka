package io.github.libreluoka.server;

import java.util.Arrays;

final class RishCommand {
    static final int MAX_ARGUMENTS = 256;
    static final int MAX_ENVIRONMENT = 512;
    static final int MAX_VALUE_LENGTH = 32768;

    static String[] command(String[] arguments) {
        String[] input = arguments == null ? new String[0] : arguments;
        validate(input, MAX_ARGUMENTS, "argument");
        if (input.length > 0 && "exec".equals(input[0])) {
            if (input.length < 2) throw new IllegalArgumentException("rish exec requires a shell path");
            return Arrays.copyOfRange(input, 1, input.length);
        }
        String[] result = new String[input.length + 1];
        result[0] = "/system/bin/sh";
        System.arraycopy(input, 0, result, 1, input.length);
        return result;
    }

    static String[] environment(String[] values, boolean rootServer) {
        if (values == null) return null;
        validate(values, MAX_ENVIRONMENT, "environment");
        boolean preserve = rootServer;
        for (String value : values) {
            if ("RISH_PRESERVE_ENV=1".equals(value)) preserve = true;
            else if ("RISH_PRESERVE_ENV=0".equals(value)) preserve = false;
        }
        return preserve ? values.clone() : null;
    }

    static String directory(String value) {
        if (value == null || value.isEmpty()) return null;
        validateValue(value, "directory");
        if (value.charAt(0) != '/') throw new IllegalArgumentException("rish cwd must be absolute");
        return value;
    }

    static String accessibleDirectory(String value) {
        String path = directory(value);
        if (path == null) return null;
        java.io.File directory = new java.io.File(path);
        return directory.isDirectory() && directory.canExecute() ? path : null;
    }

    private static void validate(String[] values, int maximum, String kind) {
        if (values.length > maximum) throw new IllegalArgumentException("too many rish " + kind + "s");
        for (String value : values) validateValue(value, kind);
    }

    private static void validateValue(String value, String kind) {
        if (value == null || value.length() > MAX_VALUE_LENGTH || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("invalid rish " + kind);
        }
    }

    private RishCommand() {}
}
