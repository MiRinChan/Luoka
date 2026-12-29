package io.github.libreluoka.server;

import java.util.ArrayList;
import java.util.List;

final class UserServiceLaunchCommand {
    private UserServiceLaunchCommand() {}

    static String[] build(String appProcess, String niceName, String token,
            String packageName, String className, int uid, int userId,
            String serverAuthority, boolean debuggable) {
        return build(appProcess, niceName, token, packageName, className, uid, userId,
                serverAuthority, debuggable, 28);
    }

    static String[] build(String appProcess, String niceName, String token,
            String packageName, String className, int uid, int userId,
            String serverAuthority, boolean debuggable, int sdkInt) {
        List<String> command = new ArrayList<>();
        command.add(appProcess);
        if (debuggable) {
            command.add("-Xcompiler-option");
            command.add("--debuggable");
            if (sdkInt >= 28) {
                command.add("-XjdwpProvider:adbconnection");
                command.add("-XjdwpOptions:suspend=n,server=y");
            } else {
                command.add("-Xrunjdwp:transport=dt_android_adb,suspend=n,server=y");
            }
        }
        command.add("/system/bin");
        command.add("--nice-name=" + niceName);
        command.add("io.github.libreluoka.server.LibreLuokaStarter");
        command.add("--token=" + token);
        command.add("--package=" + packageName);
        command.add("--class=" + className);
        command.add("--uid=" + uid);
        command.add("--user-id=" + userId);
        command.add("--server-authority=" + serverAuthority);
        if (debuggable) command.add("--debug-name=" + niceName);
        return command.toArray(new String[0]);
    }
}
