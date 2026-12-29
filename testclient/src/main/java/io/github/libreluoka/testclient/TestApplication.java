package io.github.libreluoka.testclient;

import android.app.Application;
import android.os.Build;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import rikka.shizuku.ShizukuProvider;

public final class TestApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        boolean providerProcess = getPackageName().equals(currentProcessName());
        ShizukuProvider.enableMultiProcessSupport(providerProcess);
    }

    private static String currentProcessName() {
        if (Build.VERSION.SDK_INT >= 28) {
            return Application.getProcessName();
        }
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] buffer = new byte[256];
            int length = in.read(buffer);
            if (length <= 0) return "";
            int end = 0;
            while (end < length && buffer[end] != 0) end++;
            return new String(buffer, 0, end, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return "";
        }
    }
}
