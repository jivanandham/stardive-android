package dev.stardive.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.stardive.protocol.Action
import dev.stardive.protocol.Observation
import dev.stardive.protocol.PhoneControl
import dev.stardive.protocol.SwipeDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A failure the user can act on, phrased for the status overlay. */
class PhoneError(message: String) : Exception(message)

/**
 * PhoneControl through StardiveAccessibilityService. Positions are in dp (see Contract.kt) and
 * converted to pixels here.
 *
 * - Taps and swipes are gestures, so they work on any view, including games and web content.
 *   Several taps go to the screen as one gesture with staggered strokes: a whole calculation
 *   costs about as much as one tap, as with iCTRL's grouped taps.
 * - type appends to the focused field with ACTION_SET_TEXT; enter is ACTION_IME_ENTER.
 * - open starts the app's launcher activity and returns once it is in front.
 * - Screenshots use AccessibilityService.takeScreenshot, scaled to one pixel per dp, JPEG.
 */
class AccessibilityPhoneControl(private val launcher: AppLauncher) : PhoneControl {

    private val service: StardiveAccessibilityService
        get() = StardiveAccessibilityService.instance.value
            ?: throw PhoneError("Turn on Stardive under Settings > Accessibility")

    private var lastScreenshotAt = 0L

    override suspend fun observe(includeImage: Boolean): Observation {
        val s = service
        val (widthPx, heightPx, density) = screenMetrics(s)
        val elements = withContext(Dispatchers.Default) {
            val root = activeRoot(s) ?: return@withContext emptyList()
            AndroidElementList.build(root, density, widthPx, heightPx)
        }
        val jpeg = if (includeImage) screenshot(s, density) else null
        return Observation(
            jpeg = jpeg,
            width = widthPx / density.toDouble(),
            height = heightPx / density.toDouble(),
            elements = elements,
            appPackage = activeRoot(s)?.packageName?.toString().orEmpty(),
            keyboardVisible = s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD },
        )
    }

    override suspend fun perform(action: Action, decidedFrom: Observation) {
        val s = service
        val density = screenMetrics(s).third
        when (action) {
            is Action.Tap -> {
                val e = decidedFrom.element(action.element) ?: throw PhoneError("there is no element ${action.element}")
                tapAll(s, listOf(e.centerX to e.centerY), density)
            }
            is Action.TapPoint -> tapAll(s, listOf(action.x to action.y), density)
            is Action.Type -> type(s, action.text)
            Action.Enter -> enter(s)
            is Action.Swipe -> swipe(s, action.direction)
            Action.Home -> global(s, AccessibilityService.GLOBAL_ACTION_HOME)
            Action.Back -> global(s, AccessibilityService.GLOBAL_ACTION_BACK)
            is Action.Open -> open(s, action.app)
            is Action.Wait -> delay((action.seconds.coerceIn(0.0, 10.0) * 1000).toLong())
            is Action.Confirm, is Action.Say, is Action.Done -> {}
        }
    }

    override suspend fun performTaps(taps: List<Action>, decidedFrom: Observation) {
        val s = service
        val density = screenMetrics(s).third
        val points = taps.map { tap ->
            when (tap) {
                is Action.Tap -> decidedFrom.element(tap.element)?.let { it.centerX to it.centerY }
                    ?: throw PhoneError("there is no element ${tap.element}")
                is Action.TapPoint -> tap.x to tap.y
                else -> throw IllegalArgumentException("performTaps takes taps only")
            }
        }
        tapAll(s, points, density)
    }

    // ---- Touch

    private suspend fun tapAll(s: AccessibilityService, pointsDp: List<Pair<Double, Double>>, density: Float) {
        val maxStrokes = GestureDescription.getMaxStrokeCount()
        for (chunk in pointsDp.chunked(maxStrokes)) {
            val builder = GestureDescription.Builder()
            chunk.forEachIndexed { i, (x, y) ->
                val path = Path().apply { moveTo((x * density).toFloat(), (y * density).toFloat()) }
                builder.addStroke(GestureDescription.StrokeDescription(path, i * TAP_SPACING_MS, TAP_MS))
            }
            dispatch(s, builder.build())
        }
    }

    private suspend fun swipe(s: AccessibilityService, direction: SwipeDirection) {
        val (w, h, _) = screenMetrics(s)
        val cx = w / 2f
        val cy = h / 2f
        val path = Path()
        when (direction) {
            SwipeDirection.UP -> { path.moveTo(cx, h * 0.72f); path.lineTo(cx, h * 0.28f) }
            SwipeDirection.DOWN -> { path.moveTo(cx, h * 0.28f); path.lineTo(cx, h * 0.72f) }
            SwipeDirection.LEFT -> { path.moveTo(w * 0.8f, cy); path.lineTo(w * 0.2f, cy) }
            SwipeDirection.RIGHT -> { path.moveTo(w * 0.2f, cy); path.lineTo(w * 0.8f, cy) }
        }
        dispatch(s, GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 280)).build())
    }

    private suspend fun dispatch(s: AccessibilityService, gesture: GestureDescription) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val sent = s.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(Unit) }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resumeWithException(PhoneError("the gesture was cancelled"))
                }
            }, null)
            if (!sent && cont.isActive) cont.resumeWithException(PhoneError("the phone refused the gesture"))
        }
    }

    private fun global(s: AccessibilityService, action: Int) {
        if (!s.performGlobalAction(action)) throw PhoneError("the phone refused the action")
    }

    // ---- Keyboard

    private fun focusedField(s: AccessibilityService): AccessibilityNodeInfo =
        s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: throw PhoneError("no text field has focus")

    private fun type(s: AccessibilityService, text: String) {
        val field = focusedField(s)
        val current = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw PhoneError("the field refused the text")
    }

    private fun enter(s: AccessibilityService) {
        val field = focusedField(s)
        if (!field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
            throw PhoneError("the field has no Enter action")
        }
    }

    // ---- Apps

    private suspend fun open(s: AccessibilityService, name: String) {
        val app = launcher.find(name) ?: throw PhoneError("no app called \"$name\" is installed")
        withContext(Dispatchers.Main) { s.startActivity(launcher.launchIntent(app)) }
        // Returns once the app is in front and has drawn something, like iCTRL's open.
        val deadline = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < deadline) {
            delay(100)
            val root = activeRoot(s)
            if (root?.packageName?.toString() == app.packageName && root.childCount > 0) return
        }
    }

    // ---- Screen

    private fun activeRoot(s: AccessibilityService): AccessibilityNodeInfo? =
        s.rootInActiveWindow ?: s.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root

    private fun screenMetrics(s: AccessibilityService): Triple<Int, Int, Float> {
        val wm = s.getSystemService(WindowManager::class.java)
        val bounds = wm.currentWindowMetrics.bounds
        return Triple(bounds.width(), bounds.height(), s.resources.displayMetrics.density)
    }

    private suspend fun screenshot(s: AccessibilityService, density: Float): ByteArray? {
        repeat(2) {
            val wait = MIN_SCREENSHOT_INTERVAL_MS - (System.currentTimeMillis() - lastScreenshotAt)
            if (wait > 0) delay(wait)
            lastScreenshotAt = System.currentTimeMillis()
            val bitmap = try {
                takeScreenshot(s)
            } catch (e: ScreenshotTooSoon) {
                null
            } catch (e: PhoneError) {
                // Secure windows (banking apps, lock screen) cannot be captured: look without an image.
                return null
            } ?: return@repeat
            return withContext(Dispatchers.Default) {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap, (bitmap.width / density).toInt(), (bitmap.height / density).toInt(), true,
                )
                ByteArrayOutputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                    out.toByteArray()
                }
            }
        }
        return null
    }

    private class ScreenshotTooSoon : Exception()

    private suspend fun takeScreenshot(s: AccessibilityService): Bitmap = suspendCancellableCoroutine { cont ->
        val direct = Executor { it.run() }
        s.takeScreenshot(Display.DEFAULT_DISPLAY, direct, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val buffer = result.hardwareBuffer
                val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                val bitmap = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                buffer.close()
                if (bitmap != null) cont.resume(bitmap) else cont.resumeWithException(PhoneError("the screenshot was empty"))
            }

            override fun onFailure(errorCode: Int) {
                if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    cont.resumeWithException(ScreenshotTooSoon())
                } else {
                    cont.resumeWithException(PhoneError("the screenshot failed (code $errorCode)"))
                }
            }
        })
    }

    private companion object {
        const val TAP_MS = 40L
        const val TAP_SPACING_MS = 90L
        const val MIN_SCREENSHOT_INTERVAL_MS = 340L
    }
}
