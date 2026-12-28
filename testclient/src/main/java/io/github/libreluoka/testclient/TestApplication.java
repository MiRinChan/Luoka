package io.github.libreluoka.testclient;

import android.app.Application;

import rikka.shizuku.ShizukuProvider;

public final class TestApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        boolean providerProcess = getPackageName().equals(Application.getProcessName());
        ShizukuProvider.enableMultiProcessSupport(providerProcess);
    }
}
