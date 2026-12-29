package io.github.libreluoka.naruru

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

internal object ScriptNotifications {
    const val EXTRA_OPEN_SCRIPT_ID = "io.github.libreluoka.naruru.OPEN_SCRIPT_ID"
    private const val CHANNEL = "script-notifications"

    private const val TOKEN = "script_notification_token"

    @Synchronized private fun token(context: Context): String {
        val prefs = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
        return prefs.getString(TOKEN, null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString(TOKEN, it).apply()
        }
    }

    fun consume(context: Context, intent: Intent): String? {
        val id = intent.getStringExtra(EXTRA_OPEN_SCRIPT_ID) ?: return null
        val valid = intent.getStringExtra(TOKEN) == token(context)
        intent.removeExtra(EXTRA_OPEN_SCRIPT_ID)
        intent.removeExtra(TOKEN)
        return id.takeIf { valid }
    }

    fun ensureChannel(context: Context) {
        val name = context.getString(R.string.script_notification_channel_name)
        ApiCompat.ensureNotificationChannel(
            context.getSystemService(NotificationManager::class.java),
            CHANNEL,
            name,
            NotificationManager.IMPORTANCE_DEFAULT,
        )
    }

    fun post(context: Context, scriptId: String, scriptName: String, message: String) {
        if (ApiCompat.supportsPostNotificationsPermission(Build.VERSION.SDK_INT)) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        } else if (!SystemEnvironment.areNotificationsEnabled(context)) {
            return
        }
        ensureChannel(context)
        val intent = Intent(context, NaruruActivity::class.java)
            .also { ApiCompat.setIntentIdentifierCompat(it, scriptId) }
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_SCRIPT_ID, scriptId)
            .putExtra(TOKEN, token(context))
        val target = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = ApiCompat.newNotificationBuilder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(scriptName)
            .setContentText(message)
            .setContentIntent(target)
            .setAutoCancel(true)
            .build()
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(scriptId, 0, notification)
        } catch (_: SecurityException) {
            // Permission may have changed after the check.
        }
    }
}
