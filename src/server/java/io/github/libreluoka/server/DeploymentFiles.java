package io.github.libreluoka.server;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** The fixed deployment targets in start.sh. No caller-supplied file names. */
final class DeploymentFiles {
    private static final String[] TARGET_NAMES = {
            "libreluoka_hybrid.dex",
            "liblibreluoka_server_jni.so",
            "libreluoka_process_launcher",
    };

    private DeploymentFiles() {}

    static boolean remove(File directory) {
        boolean complete = true;
        for (String name : TARGET_NAMES) {
            File file = new File(directory, name);
            try {
                FileKind kind = inspectNoFollow(file);
                if (kind == FileKind.ABSENT) continue;
                if (kind != FileKind.REGULAR) {
                    complete = false;
                    continue;
                }
                if (!file.delete() && inspectNoFollow(file) != FileKind.ABSENT) {
                    complete = false;
                }
            } catch (IOException | SecurityException error) {
                complete = false;
            }
        }
        return complete;
    }

    private enum FileKind {
        ABSENT,
        REGULAR,
        OTHER,
    }

    private static FileKind inspectNoFollow(File file) throws IOException {
        FileKind androidResult = inspectWithAndroidOs(file.getPath());
        if (androidResult != null) return androidResult;
        FileKind nioResult = inspectWithNioReflection(file);
        if (nioResult != null) return nioResult;
        if (!file.exists()) return FileKind.ABSENT;
        return file.isFile() ? FileKind.REGULAR : FileKind.OTHER;
    }

    /** Uses android.system.Os.lstat (API 21+) without compile-time android.jar dependency. */
    private static FileKind inspectWithAndroidOs(String path) throws IOException {
        try {
            Class<?> osClass = Class.forName("android.system.Os");
            Class<?> osConstants = Class.forName("android.system.OsConstants");
            Object stat = osClass.getMethod("lstat", String.class).invoke(null, path);
            int mode = stat.getClass().getField("st_mode").getInt(stat);
            boolean isReg = (Boolean) osConstants.getMethod("S_ISREG", int.class)
                    .invoke(null, mode);
            return isReg ? FileKind.REGULAR : FileKind.OTHER;
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause != null && "android.system.ErrnoException".equals(cause.getClass().getName())) {
                try {
                    int errno = cause.getClass().getField("errno").getInt(cause);
                    Class<?> osConstants = Class.forName("android.system.OsConstants");
                    int enoent = osConstants.getField("ENOENT").getInt(null);
                    if (errno == enoent) return FileKind.ABSENT;
                } catch (ReflectiveOperationException ignored) {
                }
                throw new IOException("lstat failed for " + path, cause);
            }
            return null;
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException
                | IllegalAccessException unavailable) {
            return null;
        }
    }

    /** Host-JVM fallback for unit tests (keeps java.nio.file out of DEX references). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static FileKind inspectWithNioReflection(File file) {
        try {
            Class<?> pathClass = Class.forName("java.nio.file.Path");
            Class<?> filesClass = Class.forName("java.nio.file.Files");
            Class<?> linkOptionClass = Class.forName("java.nio.file.LinkOption");
            Object path = File.class.getMethod("toPath").invoke(file);
            Object noFollow = Enum.valueOf((Class<Enum>) linkOptionClass, "NOFOLLOW_LINKS");
            Object options = Array.newInstance(linkOptionClass, 1);
            Array.set(options, 0, noFollow);
            Method notExists = filesClass.getMethod("notExists", pathClass, options.getClass());
            if ((Boolean) notExists.invoke(null, path, options)) {
                return FileKind.ABSENT;
            }
            Method isRegular = filesClass.getMethod("isRegularFile", pathClass, options.getClass());
            return (Boolean) isRegular.invoke(null, path, options)
                    ? FileKind.REGULAR : FileKind.OTHER;
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }
}
