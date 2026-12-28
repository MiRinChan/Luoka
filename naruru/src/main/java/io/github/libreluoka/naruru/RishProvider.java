package io.github.libreluoka.naruru;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import moe.shizuku.api.BinderContainer;
import io.github.libreluoka.naruru.scripts.ScriptBus;
import rikka.shizuku.Shizuku;

/**
 * Exported ContentProvider (authority {@code moe.shizuku.privileged.api.rish}) that hands the
 * live server {@link IBinder} to {@code rish} terminal launches via {@code call("getBinder")}.
 *
 * <p>No CRUD methods or secondary {@code call} methods are exposed.
 */
public final class RishProvider extends ContentProvider {
    static final String METHOD_GET_BINDER = "getBinder";
    static final String EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER";

    @Override
    public boolean onCreate() {
        if (getContext() != null) ScriptBus.initialize(getContext());
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        return binderResult(method);
    }

    static Bundle binderResult(String method) {
        if (!ScriptBus.isRishEnabled() || !METHOD_GET_BINDER.equals(method)) {
            return null;
        }
        IBinder binder = Shizuku.getBinder();
        if (binder == null || !binder.isBinderAlive()) {
            return null;
        }
        Bundle result = new Bundle();
        result.putParcelable(EXTRA_BINDER, new BinderContainer(binder));
        return result;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
