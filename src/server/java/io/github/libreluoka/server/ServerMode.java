package io.github.libreluoka.server;

final class ServerMode {
    static final int ROOT_UID = 0;
    static final int SHELL_UID = 2000;

    private ServerMode() {}

    static int fromUid(int uid) {
        if (uid == ROOT_UID) return GrantRecord.MODE_ROOT;
        if (uid == SHELL_UID) return GrantRecord.MODE_SHELL;
        throw new SecurityException("unsupported server uid: " + uid);
    }

    static String nameOf(int mode) {
        switch (mode) {
            case GrantRecord.MODE_SHELL: return "shell";
            case GrantRecord.MODE_ROOT: return "root";
            case GrantRecord.MODE_MODULE: return "module";
            default: throw new IllegalArgumentException("unknown server mode: " + mode);
        }
    }
}
