package io.github.libreluoka.naruru

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.libreluoka.naruru.ui.PermissionDialogCard
import io.github.libreluoka.naruru.ui.PermissionDialogUiState
import io.github.libreluoka.naruru.ui.PermissionPromptPhase
import io.github.libreluoka.naruru.ui.theme.NaruruTheme

/**
 * Accessible Jetpack Compose (Material 3) permission confirmation dialog.
 *
 * Waits for the privileged server transaction (`dispatchPermissionConfirmationResult`
 * or `updateFlagsForUid`) to complete before finishing, staying open with a retry
 * state if the server is temporarily unreachable.
 */
class PermissionDialogActivity : ComponentActivity() {

    private val touchGuard = PermissionTouchGuard()
    private var request: PermissionRequest? = null
    private var packageNameValue: String = ""
    private var uid: Int = -1
    private var pid: Int = -1
    private var userId: Int = 0
    private var requestCode: Int = 0
    private var presentationId: Int = 0
    private var presentationNonce: String = ""
    private var dialogRegistered: Boolean = false

    private var promptPhase by mutableStateOf(PermissionPromptPhase.Prompt)
    private var appIcon by mutableStateOf<ImageBitmap?>(null)

    private val resolutionListener = PermissionRequest.ResolutionListener {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) syncFromRequest()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NaruruBridge.onPermissionDialogCreated()
        dialogRegistered = true

        val resolved = PermissionRequestIntent.findOrRestore(intent)
        request = resolved
        if (resolved != null) {
            presentationId = resolved.presentationId
            presentationNonce = resolved.presentationNonce
            packageNameValue = resolved.packageName.orEmpty()
            uid = resolved.uid
            pid = resolved.pid
            userId = resolved.userId
            requestCode = resolved.requestCode
        }

        if (packageNameValue.isEmpty() || uid < 0) {
            Log.w(TAG, "Missing package/uid; finishing")
            finish()
            return
        }

        window.setHideOverlayWindows(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val label = AppLabelResolver.resolve(this, userId, packageNameValue)
        appIcon = loadRequesterIcon(userId, packageNameValue)
        // A requester may die after another app has covered this dialog.
        resolved?.addResolutionListener(resolutionListener)

        setContent {
            BackHandler(enabled = promptPhase != PermissionPromptPhase.Resolving) {
                finish()
            }
            NaruruTheme() {
                PermissionDialogCard(
                    state = PermissionDialogUiState(
                        packageName = packageNameValue,
                        appLabel = label,
                        userId = userId,
                        phase = promptPhase,
                        icon = appIcon,
                    ),
                    onAllow = { applyDecision(allow = true) },
                    onDeny = { applyDecision(allow = false) },
                    onRetry = {
                        val current = request ?: return@PermissionDialogCard
                        val attempt = current.retryResolution()
                        if (attempt != PermissionRequest.NO_RESOLUTION_ATTEMPT) {
                            applyResolution(current, attempt)
                        }
                    },
                    onCancel = { finish() },
                )
            }
        }

        Log.i(
            TAG,
            "PERMISSION_DIALOG_VISIBLE requestCode=$requestCode" +
                " presentationId=$presentationId uid=$uid pid=$pid",
        )
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (touchGuard.check(event.actionMasked, event.flags)) {
            PermissionTouchGuard.Result.Pass -> return super.dispatchTouchEvent(event)
            PermissionTouchGuard.Result.Ignore -> return true
            PermissionTouchGuard.Result.Block -> {
                // A previously delivered DOWN must never complete after an overlay appears.
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
                Toast.makeText(this, R.string.permission_obscured, Toast.LENGTH_SHORT).show()
                return true
            }
        }
    }

    private fun loadRequesterIcon(targetUserId: Int, pkg: String): ImageBitmap? {
        if (targetUserId != Process.myUid() / PER_USER_RANGE) return null
        return try {
            val drawable = packageManager.getApplicationIcon(pkg)
            val sizePx = (48f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val oldBounds = drawable.copyBounds()
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(Canvas(bitmap))
            drawable.setBounds(oldBounds)
            bitmap.asImageBitmap()
        } catch (ignored: PackageManager.NameNotFoundException) {
            null
        } catch (error: RuntimeException) {
            Log.w(TAG, "Failed to load requester icon for $pkg", error)
            null
        }
    }

    private fun syncFromRequest() {
        val current = request ?: return
        val snapshot = current.resolutionSnapshot()
        when (snapshot.state) {
            PermissionRequest.ResolutionState.PROMPT -> promptPhase = PermissionPromptPhase.Prompt
            PermissionRequest.ResolutionState.RESOLVING -> promptPhase = PermissionPromptPhase.Resolving
            PermissionRequest.ResolutionState.ERROR -> promptPhase = PermissionPromptPhase.Error
            PermissionRequest.ResolutionState.RESOLVED -> {
                setResult(RESULT_OK, resultIntent(snapshot.allowed))
                if (!isFinishing) finish()
            }
            PermissionRequest.ResolutionState.CANCELED -> finish()
            null -> Unit
        }
    }

    private fun applyDecision(allow: Boolean) {
        val current = request ?: return
        val attempt = current.tryBeginResolution(allow, false)
        if (attempt == PermissionRequest.NO_RESOLUTION_ATTEMPT) {
            syncFromRequest()
            return
        }
        syncFromRequest()
        applyResolution(current, attempt)
    }

    private fun applyResolution(current: PermissionRequest, attempt: Long) {
        val decision = current.resolutionSnapshot()
        val allowFinal = decision.allowed
        val oneTimeFinal = decision.oneTime

        val worker = Thread({
            val ok = if (pid >= 0) {
                NaruruBridge.dispatchPermissionConfirmationResult(
                    uid,
                    pid,
                    requestCode,
                    current.requestToken,
                    allowFinal,
                    oneTimeFinal,
                )
            } else {
                val value = if (allowFinal) {
                    NaruruBridge.WIRE_FLAG_ALLOWED
                } else {
                    NaruruBridge.WIRE_FLAG_DENIED
                }
                NaruruBridge.updateFlagsForUid(uid, NaruruBridge.WIRE_FLAG_MASK, value)
            }
            if (ok) {
                if (current.completeResolution(attempt)) {
                    val next = NaruruBridge.completeRequestAndGetNext(
                        presentationId,
                        presentationNonce,
                    )
                    if (next != null) surfaceNextRequest(next)
                }
            } else {
                current.failResolution(attempt, "server transaction failed")
            }
        }, "perm-decide")

        try {
            worker.start()
        } catch (error: RuntimeException) {
            current.failResolution(attempt, "decision worker failed")
            Log.e(TAG, "Could not start permission decision worker", error)
        }
    }

    private fun surfaceNextRequest(next: PermissionRequest) {
        runOnUiThread {
            if (!NaruruBridge.isOldestPendingRequest(next) || next.launchFromServer()) {
                return@runOnUiThread
            }
            if (isDestroyed) {
                Log.w(TAG, "Next permission request remains pending")
                return@runOnUiThread
            }
            val nextIntent = Intent(this, PermissionDialogActivity::class.java)
            PermissionRequestIntent.put(nextIntent, next)
            try {
                startActivity(nextIntent)
            } catch (error: RuntimeException) {
                Log.w(TAG, "Could not show the next permission request; it remains pending", error)
            }
        }
    }

    private fun resultIntent(allowed: Boolean): Intent = Intent().apply {
        putExtra("allowed", allowed)
        putExtra(EXTRA_PACKAGE, packageNameValue)
        putExtra(EXTRA_UID, uid)
        putExtra(EXTRA_REQUEST_CODE, requestCode)
    }

    override fun onDestroy() {
        request?.removeResolutionListener(resolutionListener)
        if (dialogRegistered) NaruruBridge.onPermissionDialogDestroyed()
        Log.i(
            TAG,
            "PERMISSION_DIALOG_DISMISSED requestCode=$requestCode presentationId=$presentationId",
        )
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PermissionDialog"
        private const val PER_USER_RANGE = 100_000

        const val EXTRA_PACKAGE = "packageName"
        const val EXTRA_UID = "uid"
        const val EXTRA_REQUEST_CODE = "requestCode"
    }
}
