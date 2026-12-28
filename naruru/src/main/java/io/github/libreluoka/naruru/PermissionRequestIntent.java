package io.github.libreluoka.naruru;

import android.content.Intent;
import android.util.Log;

final class PermissionRequestIntent {
    private static final String TAG = "PermissionRequestIntent";
    private static final String PREFIX = "io.github.libreluoka.naruru.permission.";

    static final String EXTRA_PRESENTATION_ID = PREFIX + "presentationId";
    static final String EXTRA_PRESENTATION_NONCE = PREFIX + "presentationNonce";

    private static final String EXTRA_USER_ID = PREFIX + "userId";
    private static final String EXTRA_UID = PREFIX + "uid";
    private static final String EXTRA_PID = PREFIX + "pid";
    private static final String EXTRA_REQUEST_CODE = PREFIX + "requestCode";
    private static final String EXTRA_SERVER_MODE = PREFIX + "serverMode";
    private static final String EXTRA_PACKAGE_NAME = PREFIX + "packageName";
    private static final String EXTRA_SIGNING_DIGEST = PREFIX + "signingDigest";
    private static final String EXTRA_REQUEST_TOKEN = PREFIX + "requestToken";

    private PermissionRequestIntent() {}

    static void put(Intent intent, PermissionRequest request) {
        intent.putExtra(EXTRA_PRESENTATION_ID, request.presentationId);
        intent.putExtra(EXTRA_PRESENTATION_NONCE, request.presentationNonce);
        intent.putExtra(EXTRA_USER_ID, request.userId);
        intent.putExtra(EXTRA_UID, request.uid);
        intent.putExtra(EXTRA_PID, request.pid);
        intent.putExtra(EXTRA_REQUEST_CODE, request.requestCode);
        intent.putExtra(EXTRA_SERVER_MODE, request.serverMode);
        intent.putExtra(EXTRA_PACKAGE_NAME, request.packageName);
        intent.putExtra(EXTRA_SIGNING_DIGEST, request.signingDigest);
        intent.putExtra(EXTRA_REQUEST_TOKEN, request.requestToken);
    }

    static PermissionRequest findOrRestore(Intent intent) {
        if (intent == null) return null;
        int presentationId = intent.getIntExtra(EXTRA_PRESENTATION_ID, -1);
        String nonce = intent.getStringExtra(EXTRA_PRESENTATION_NONCE);
        PermissionRequest current = NaruruBridge.getRequest(presentationId, nonce);
        if (current != null) return current;

        int userId = intent.getIntExtra(EXTRA_USER_ID, -1);
        int uid = intent.getIntExtra(EXTRA_UID, -1);
        int pid = intent.getIntExtra(EXTRA_PID, -1);
        int requestCode = intent.getIntExtra(EXTRA_REQUEST_CODE, 0);
        int serverMode = intent.getIntExtra(EXTRA_SERVER_MODE, -1);
        String packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME);
        String signingDigest = intent.getStringExtra(EXTRA_SIGNING_DIGEST);
        String requestToken = intent.getStringExtra(EXTRA_REQUEST_TOKEN);
        if (uid < 0 || pid <= 0 || userId != uid / 100000
                || serverMode < 0 || serverMode > 2
                || packageName == null || packageName.isEmpty()) {
            return null;
        }
        try {
            return NaruruBridge.restorePermissionRequest(
                    userId, uid, pid, requestCode, serverMode, packageName, signingDigest,
                    requestToken, presentationId, nonce);
        } catch (IllegalArgumentException error) {
            Log.w(TAG, "Rejected changed permission request identity", error);
            return null;
        }
    }
}
