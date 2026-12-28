package io.github.libreluoka.testclient;

import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;

import rikka.shizuku.ShizukuProvider;

/** Provider fault injector used only by the API 37 regression gate. */
public final class FaultInjectingShizukuProvider extends ShizukuProvider {
    private static final String SETTING = "libreluoka_provider_fault";

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null) {
            throw new IllegalStateException("provider context unavailable");
        }
        String mode = Settings.Global.getString(
                context.getContentResolver(), SETTING);
        int pid = Process.myPid();
        if (("throw:" + pid).equals(mode)) {
            throw new IllegalStateException("injected ordinary provider failure");
        }
        if (("die:" + pid).equals(mode)) {
            Process.killProcess(pid);
            throw new IllegalStateException("provider process termination requested");
        }
        return super.call(method, arg, extras);
    }
}
