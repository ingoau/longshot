package au.ingo.longshot.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import au.ingo.longshot.LongshotApp
import au.ingo.longshot.data.CameraProfile
import au.ingo.longshot.data.NormPoint
import au.ingo.longshot.data.RegionMode
import au.ingo.longshot.data.ShutterMethod
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The core engine's hands and eyes: tracks the foreground app, takes screenshots, clicks nodes,
 * dispatches taps, and launches camera apps (accessibility services are exempt from background
 * activity start restrictions).
 */
class LongshotAccessibilityService : AccessibilityService() {
    private val engine get() = (application as LongshotApp).engine
    private var orientationListener: OrientationEventListener? = null
    @Volatile private var deviceOrientation = 0
    private var ignoredPackages: Set<String> = emptySet()
    private var overlay: CalibrationOverlay? = null

    private var cachedRegion: Rect? = null
    private var cachedRegionPkg: String? = null
    private var cachedRegionAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val imes = runCatching {
            getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }
        }.getOrDefault(emptyList())
        ignoredPackages = setOf(packageName, "com.android.systemui") + imes
        engine.attach(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        engine.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        setOrientationTracking(false)
        overlay?.dismiss()
        engine.detach(this)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return
        val pkg = activeAppPackage() ?: event.packageName?.toString() ?: return
        if (pkg in ignoredPackages) return
        engine.onForegroundEvent(pkg)
    }

    /** Package of the active application window, if any. */
    private fun activeAppPackage(): String? = runCatching {
        val wins = windows
        val app = wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            ?: wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
        app?.root?.packageName?.toString()
    }.getOrNull()

    /** Live check of the foreground app (used for the safety check before every capture/tap). */
    fun currentForeground(): String? = activeAppPackage()?.takeIf { it !in ignoredPackages }

    private fun rootsFor(pkg: String): List<AccessibilityNodeInfo> {
        val roots = runCatching { windows.mapNotNull { it.root }.filter { it.packageName?.toString() == pkg } }
            .getOrDefault(emptyList())
        return roots.ifEmpty { listOfNotNull(rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }) }
    }

    // ---------------------------------------------------------------- display

    @Suppress("DEPRECATION")
    fun displaySize(): Point {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return Point().also { d.getRealSize(it) }
    }

    private fun displayRotation(): Int =
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0

    fun setOrientationTracking(on: Boolean) {
        if (on && orientationListener == null) {
            orientationListener = object : OrientationEventListener(this) {
                override fun onOrientationChanged(orientation: Int) {
                    if (orientation == ORIENTATION_UNKNOWN) return
                    deviceOrientation = ((orientation + 45) / 90 * 90) % 360
                }
            }.also { if (it.canDetectOrientation()) it.enable() }
        } else if (!on) {
            orientationListener?.disable()
            orientationListener = null
        }
    }

    /**
     * Clockwise rotation that makes the screenshot's content upright for the watch, which is always
     * held upright. Camera apps that lock their UI to portrait leave the scene sideways in the
     * screenshot when the phone is held in landscape; apps that rotate their UI need no rotation.
     */
    fun contentRotation(): Int {
        val expected = when (displayRotation()) {
            Surface.ROTATION_90 -> 270
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 90
            else -> 0
        }
        return (deviceOrientation - expected + 360) % 360
    }

    // ---------------------------------------------------------------- screenshot

    data class Shot(val bitmap: Bitmap?, val error: String?)

    suspend fun screenshot(): Shot {
        repeat(4) { attempt ->
            val (bmp, code) = screenshotOnce()
            if (bmp != null) return Shot(bmp, null)
            if (code != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                val msg = when (code) {
                    ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "The camera app blocks screenshots"
                    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "No screenshot permission"
                    ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Screen unavailable"
                    else -> "Screenshot failed ($code)"
                }
                return Shot(null, msg)
            }
            delay(350L * (attempt + 1))
        }
        return Shot(null, "Screenshots are rate-limited, try again")
    }

    private suspend fun screenshotOnce(): Pair<Bitmap?, Int> = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                hw?.recycle()
                result.hardwareBuffer.close()
                if (cont.isActive) cont.resume(sw to 0) else sw?.recycle()
            }

            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(null to errorCode)
            }
        })
    }

    /** The preview region in screenshot pixels. */
    fun previewRegion(profile: CameraProfile, width: Int, height: Int): Rect {
        val custom = profile.customRegion
        if (profile.regionMode == RegionMode.CUSTOM && custom != null) {
            return Rect(
                (custom.left * width).toInt(), (custom.top * height).toInt(),
                (custom.right * width).toInt(), (custom.bottom * height).toInt(),
            )
        }
        val now = System.currentTimeMillis()
        if (cachedRegionPkg != profile.packageName || now - cachedRegionAt > 3000) {
            cachedRegion = NodeHeuristics.findPreviewBounds(rootsFor(profile.packageName))
            cachedRegionPkg = profile.packageName
            cachedRegionAt = now
        }
        return cachedRegion?.let { Rect(it) } ?: Rect(0, 0, width, height)
    }

    // ---------------------------------------------------------------- actions

    suspend fun tap(point: NormPoint): Boolean {
        val size = displaySize()
        return tapAt(point.x * size.x, point.y * size.y)
    }

    private suspend fun tapAt(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }

            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)
        if (!accepted && cont.isActive) cont.resume(false)
    }

    data class ShutterOutcome(val success: Boolean, val method: String)

    /** The shutter fallback chain: accessibility node click -> calibrated tap -> headset hook key. */
    suspend fun pressShutter(profile: CameraProfile): ShutterOutcome {
        val chain = when (profile.shutterMethod) {
            ShutterMethod.AUTO -> listOf(ShutterMethod.NODE, ShutterMethod.TAP, ShutterMethod.HEADSET_HOOK)
            else -> listOf(profile.shutterMethod)
        }
        for (method in chain) {
            val ok = when (method) {
                ShutterMethod.NODE -> NodeHeuristics.findShutter(rootsFor(profile.packageName))
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                ShutterMethod.TAP -> profile.shutterTap?.let { tap(it) } == true
                ShutterMethod.HEADSET_HOOK -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    performGlobalAction(GLOBAL_ACTION_KEYCODE_HEADSETHOOK)
                ShutterMethod.AUTO -> false
            }
            Log.i(TAG, "shutter via $method: $ok")
            if (ok) {
                return ShutterOutcome(true, when (method) {
                    ShutterMethod.NODE -> "button"
                    ShutterMethod.TAP -> "tap"
                    else -> "headset key"
                })
            }
        }
        return ShutterOutcome(false, if (profile.shutterMethod == ShutterMethod.TAP && profile.shutterTap == null) "not calibrated" else "no method worked")
    }

    /** Launch a camera app. Uses the secure (lock screen) camera intent when the device is locked. */
    fun launchCamera(pkg: String, locked: Boolean): Boolean {
        val pm = packageManager
        val intent = if (locked) {
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE).setPackage(pkg)
                .takeIf { it.resolveActivity(pm) != null }
                ?: pm.getLaunchIntentForPackage(pkg)
        } else {
            pm.getLaunchIntentForPackage(pkg)
                ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).setPackage(pkg).takeIf { it.resolveActivity(pm) != null }
        } ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { startActivity(intent) }.onFailure { Log.w(TAG, "launch failed", it) }.isSuccess
    }

    fun bringLongshotToFront() {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { startActivity(intent) }
    }

    // ---------------------------------------------------------------- calibration overlay

    fun showCalibration(mode: CalibrationOverlay.Mode, title: String, onResult: (CalibrationOverlay.Result?) -> Unit) {
        overlay?.dismiss()
        overlay = CalibrationOverlay(this, mode, title, onTest = { p -> tap(p) }) { result ->
            overlay = null
            onResult(result)
        }.also { it.show() }
    }

    companion object {
        private const val TAG = "LongshotA11y"
    }
}
