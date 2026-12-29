package io.github.libreluoka.naruru

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal object AppIconLoader {
    fun load(context: Context, packageName: String, sizePx: Int, tag: String): ImageBitmap? = try {
        val drawable = context.packageManager.getApplicationIcon(packageName)
        val clamped = sizePx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(clamped, clamped, Bitmap.Config.ARGB_8888)
        val previousBounds = drawable.copyBounds()
        drawable.setBounds(0, 0, clamped, clamped)
        drawable.draw(Canvas(bitmap))
        drawable.setBounds(previousBounds)
        bitmap.asImageBitmap()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (error: RuntimeException) {
        Log.w(tag, "icon load failed for $packageName", error)
        null
    }
}
