package io.github.libreluoka.naruru;

import android.accessibilityservice.AccessibilityService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opt-in accessibility helper for Android TV devices where Wireless debugging pairing codes
 * are displayed in Settings and notification Reply actions are unavailable.
 * Automatically disables itself after 60 seconds or once a pairing request is submitted.
 */
public final class TvPairingAccessibilityService extends AccessibilityService {
    private static final long TIMEOUT_MS = 60_000L;
    private static final String TV_SETTINGS_PACKAGE = "com.android.tv.settings";
    private static final Pattern CODE_PATTERN = Pattern.compile("\\b([0-9]{6})\\b");
    private static final Pattern ENDPOINT_PATTERN =
            Pattern.compile("((?:\\[[0-9a-fA-F:]+\\]|(?:\\d{1,3}\\.){3}\\d{1,3}):\\d{2,5})");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeoutTask = this::stopAndDisable;
    private String lastSubmittedPair = "";
    private volatile boolean activeWindow;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeWindow = true;
        handler.removeCallbacks(timeoutTask);
        handler.postDelayed(timeoutTask, TIMEOUT_MS);
    }

    @Override
    public void onDestroy() {
        activeWindow = false;
        handler.removeCallbacks(timeoutTask);
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!activeWindow || event == null || Build.VERSION.SDK_INT < 30
                || !SystemEnvironment.isTvDevice(this)) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !TV_SETTINGS_PACKAGE.equals(pkg.toString())) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        StringBuilder collected = new StringBuilder();
        try {
            collectText(root, collected, 0);
        } finally {
            recycleNode(root);
        }
        String text = collected.toString();
        Matcher codeMatcher = CODE_PATTERN.matcher(text);
        Matcher endpointMatcher = ENDPOINT_PATTERN.matcher(text);
        if (!codeMatcher.find() || !endpointMatcher.find()) return;
        String endpoint = endpointMatcher.group(1);
        String code = codeMatcher.group(1);
        String key = endpoint + "#" + code;
        if (key.equals(lastSubmittedPair)) return;
        lastSubmittedPair = key;
        WirelessAdbController.pair(this, endpoint, code);
        stopAndDisable();
    }

    private void stopAndDisable() {
        activeWindow = false;
        handler.removeCallbacks(timeoutTask);
        if (Build.VERSION.SDK_INT >= 24) {
            disableSelf();
        }
    }

    private static void collectText(AccessibilityNodeInfo node, StringBuilder out, int depth) {
        if (node == null || depth > 12 || out.length() > 4096) return;
        if (node.getText() != null) {
            out.append(node.getText()).append(' ');
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try {
                collectText(child, out, depth + 1);
            } finally {
                recycleNode(child);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void recycleNode(AccessibilityNodeInfo node) {
        if (Build.VERSION.SDK_INT < 33) {
            node.recycle();
        }
    }

    @Override
    public void onInterrupt() {}
}
