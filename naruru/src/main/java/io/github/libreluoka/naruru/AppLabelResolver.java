package io.github.libreluoka.naruru;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves human-readable application labels for packages in the manager's own user,
 * caching entries by {@code (userId, packageName, lastUpdateTime)} and falling back
 * to the package name for other users or missing/blank labels.
 */
final class AppLabelResolver {
    private static final int PER_USER_RANGE = 100000;
    static final int MAX_LABEL_CODE_POINTS = 64;

    private static final class CachedLabel {
        final long lastUpdateTime;
        final String label;

        CachedLabel(long lastUpdateTime, String label) {
            this.lastUpdateTime = lastUpdateTime;
            this.label = label;
        }
    }

    private static final ConcurrentHashMap<String, CachedLabel> cache = new ConcurrentHashMap<>();

    private AppLabelResolver() {}

    static boolean canQueryPackageManager(int targetUserId, int managerUserId) {
        return targetUserId >= 0 && targetUserId == managerUserId;
    }

    static String sanitize(CharSequence rawLabel, String fallbackPackage) {
        String fallback = fallbackPackage != null ? fallbackPackage : "";
        if (rawLabel == null) return fallback;
        String text = rawLabel.toString();
        StringBuilder cleaned = new StringBuilder(Math.min(text.length(), MAX_LABEL_CODE_POINTS));
        boolean pendingSpace = false;
        int codePoints = 0;
        for (int index = 0; index < text.length() && codePoints < MAX_LABEL_CODE_POINTS; ) {
            int cp = text.codePointAt(index);
            index += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.FORMAT) {
                continue;
            }
            if (cp == '\r' || cp == '\n' || cp == '\t' || Character.isISOControl(cp)
                    || Character.isWhitespace(cp)) {
                if (cleaned.length() > 0) pendingSpace = true;
                continue;
            }
            if (pendingSpace) {
                if (codePoints + 1 >= MAX_LABEL_CODE_POINTS) break;
                cleaned.append(' ');
                codePoints++;
                pendingSpace = false;
            }
            cleaned.appendCodePoint(cp);
            codePoints++;
        }
        String result = cleaned.toString().trim();
        return result.isEmpty() ? fallback : result;
    }

    static String resolve(Context context, int userId, String packageName) {
        if (packageName == null || packageName.isEmpty()) return "";
        int managerUserId = Process.myUid() / PER_USER_RANGE;
        if (context == null || !canQueryPackageManager(userId, managerUserId)) {
            return packageName;
        }
        PackageManager pm = context.getPackageManager();
        if (pm == null) return packageName;

        String cacheKey = userId + "\u0000" + packageName;
        try {
            PackageInfo info = pm.getPackageInfo(packageName, 0);
            if (info == null) return packageName;
            CachedLabel cached = cache.get(cacheKey);
            if (cached != null && cached.lastUpdateTime == info.lastUpdateTime) {
                return cached.label;
            }
            ApplicationInfo appInfo = info.applicationInfo;
            CharSequence rawLabel = appInfo != null ? pm.getApplicationLabel(appInfo) : null;
            String label = sanitize(rawLabel, packageName);
            cache.put(cacheKey, new CachedLabel(info.lastUpdateTime, label));
            return label;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            cache.remove(cacheKey);
            return packageName;
        }
    }
}
