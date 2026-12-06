package au.ingo.longshot.engine

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import au.ingo.longshot.data.AppSettings
import au.ingo.longshot.data.CameraProfile
import au.ingo.longshot.data.RegionMode
import au.ingo.longshot.data.ReviewDuration
import au.ingo.longshot.data.SettingsRepository
import au.ingo.longshot.pebble.Protocol
import au.ingo.longshot.pebble.Protocol.Key
import au.ingo.longshot.pebble.WatchLink
import au.ingo.longshot.pebble.WatchLink.Companion.bytes
import au.ingo.longshot.pebble.WatchLink.Companion.i32
import au.ingo.longshot.pebble.WatchLink.Companion.intOf
import au.ingo.longshot.pebble.WatchLink.Companion.text
import au.ingo.longshot.pebble.WatchLink.Companion.textOf
import au.ingo.longshot.pebble.WatchLink.Companion.u32
import au.ingo.longshot.pebble.WatchLink.Companion.u8
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the watch session: who started it, which camera profile is active, linking the watch
 * app to camera apps, preview frames with ack-based flow control, shutter and tap actions, and the
 * always-on safety check (never capture or tap unless the active profile's app is in front).
 *
 * All state is touched on the main thread only.
 */
class Engine(
    private val context: Context,
    private val repo: SettingsRepository,
    private val link: WatchLink,
    private val scope: CoroutineScope,
) {
    enum class Origin { PHONE, WATCH }

    data class UiState(
        val serviceConnected: Boolean = false,
        val watchAppOpen: Boolean = false,
        val foreground: String? = null,
        val lastWatchMessage: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    private var service: LongshotAccessibilityService? = null
    private var rawForeground: String? = null
    private var stableForeground: String? = null
    private var debounceJob: Job? = null

    private var watchAppOpen = false
    /** Who started this session; prevents open/close loops between phone and watch. */
    private var origin: Origin? = null
    private var activeProfileId: String? = null
    private var watch: WatchInfo? = null

    private var frameJob: Job? = null
    private var frameTimeoutJob: Job? = null
    private var frameInFlight = false
    private var frameId = 0L
    private var live = false
    private var lastReview: EncodedFrame? = null
    private var calibrating = false

    private val settings: AppSettings get() = repo.current

    init {
        // Re-send the config when settings that affect the watch change.
        scope.launch {
            repo.settings
                .map { s -> listOf(s.buttons, s.menuOrder, s.profiles, s.contrast, s.review, s.vibrateOnCapture, s.startLiveOnOpen) }
                .distinctUntilChanged()
                .drop(1)
                .collect { if (watchAppOpen && watch != null) sendConfig() }
        }
    }

    // ------------------------------------------------------------------ service lifecycle

    fun attach(s: LongshotAccessibilityService) {
        service = s
        _state.update { it.copy(serviceConnected = true) }
        if (watchAppOpen) {
            s.setOrientationTracking(true)
            sendStatus(Protocol.STATUS_OK, "Ready")
        }
    }

    fun detach(s: LongshotAccessibilityService) {
        if (service !== s) return
        service = null
        stopCapture()
        _state.update { it.copy(serviceConnected = false) }
        sendStatus(Protocol.STATUS_ERROR, "Longshot accessibility service turned off")
    }

    private fun activeProfile(): CameraProfile? = settings.profile(activeProfileId)

    // ------------------------------------------------------------------ foreground / linking

    fun onForegroundEvent(pkg: String) {
        if (pkg == rawForeground) return
        rawForeground = pkg
        _state.update { it.copy(foreground = pkg) }

        // Safety: stop capturing at once when the camera app leaves; linking waits for the debounce.
        val active = activeProfile()
        if (active != null && pkg != active.packageName && (live || frameInFlight)) {
            stopCapture()
            sendStatus(Protocol.STATUS_PAUSED, "Paused: ${active.label} is not in front")
        }
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            onStableForeground(pkg)
        }
    }

    private fun onStableForeground(pkg: String) {
        if (pkg == stableForeground) return
        val previous = stableForeground
        stableForeground = pkg
        if (calibrating) return
        val s = settings
        val profile = s.profileForPackage(pkg)
        if (profile != null) {
            activeProfileId = profile.id
            scope.launch { repo.update { it.copy(lastUsedProfileId = profile.id) } }
            if (watchAppOpen) {
                sendConfig()
                sendStatus(Protocol.STATUS_OK, "Ready")
            } else if (profile.linkWatchApp && origin == null) {
                origin = Origin.PHONE
                scope.launch {
                    if (!link.startApp()) {
                        Log.i(TAG, "could not start the watch app")
                        if (!watchAppOpen) origin = null
                    }
                }
            }
        } else if (previous != null && s.profileForPackage(previous) != null) {
            // A camera app left the foreground.
            val left = s.profileForPackage(previous)
            stopCapture()
            if (origin == Origin.PHONE && left?.linkWatchApp == true) {
                // We opened the watch app, so we close it.
                origin = null
                scope.launch { link.stopApp() }
            } else if (watchAppOpen) {
                sendStatus(Protocol.STATUS_PAUSED, "Paused: open ${left?.label ?: "the camera app"} on the phone")
            }
        }
    }

    // ------------------------------------------------------------------ watch events

    fun onWatchAppOpened() = scope.launch {
        watchAppOpen = true
        if (origin == null) origin = Origin.WATCH
        service?.setOrientationTracking(true)
        _state.update { it.copy(watchAppOpen = true) }
    }

    fun onWatchAppClosed() = scope.launch {
        watchAppOpen = false
        origin = null
        stopCapture()
        service?.setOrientationTracking(false)
        _state.update { it.copy(watchAppOpen = false) }
    }

    fun onWatchMessage(data: PebbleDictionary) = scope.launch {
        val cmd = intOf(data[Key.CMD])
        val arg = intOf(data[Key.ARG])
        _state.update { it.copy(lastWatchMessage = "cmd $cmd") }
        when (cmd) {
            Protocol.CMD_HELLO -> onHello(
                WatchInfo(
                    width = intOf(data[Key.WIDTH]).takeIf { it > 0 } ?: 144,
                    height = intOf(data[Key.HEIGHT]).takeIf { it > 0 } ?: 168,
                    color = intOf(data[Key.COLOR]) != 0,
                    round = intOf(data[Key.ROUND]) != 0,
                    inboxSize = intOf(data[Key.INBOX]).takeIf { it > 0 } ?: 1024,
                    platform = textOf(data[Key.TEXT]),
                ),
            )
            Protocol.CMD_REQ_FRAME -> {
                live = arg == 1
                captureAndSend(review = false)
            }
            Protocol.CMD_FRAME_ACK -> {
                val id = intOf(data[Key.FRAME_ID]).toLong() and 0xffffffffL
                if (id == frameId) {
                    frameInFlight = false
                    frameTimeoutJob?.cancel()
                }
                if (arg == 1) {
                    live = true
                    captureAndSend(review = false)
                } else {
                    live = false
                }
            }
            Protocol.CMD_SHUTTER -> shutter()
            Protocol.CMD_TAP -> customTap(arg)
            Protocol.CMD_STOP -> stopCapture()
            Protocol.CMD_CONTRAST -> repo.update { it.copy(contrast = arg.coerceIn(50, 200)) }
            Protocol.CMD_SWITCH -> settings.profiles.getOrNull(arg)?.let { switchTo(it) }
            Protocol.CMD_REVIEW_LAST -> reviewLast()
        }
    }

    private suspend fun onHello(info: WatchInfo) {
        watch = info
        watchAppOpen = true
        if (origin == null) origin = Origin.WATCH
        _state.update { it.copy(watchAppOpen = true) }
        service?.setOrientationTracking(true)
        repo.update { it.copy(watchAppLastSeen = System.currentTimeMillis(), watchPlatform = info.platform) }

        val s = settings
        val fg = service?.currentForeground() ?: rawForeground
        val fgProfile = s.profileForPackage(fg)
        if (fgProfile != null) activeProfileId = fgProfile.id
        else if (activeProfile() == null) activeProfileId = s.launchProfile()?.id

        sendConfig()
        when {
            service == null -> sendStatus(Protocol.STATUS_ERROR, "Turn on Longshot in the phone's Accessibility settings")
            fgProfile != null -> sendStatus(Protocol.STATUS_OK, "Ready")
            origin == Origin.WATCH && s.watchCanLaunchCamera -> {
                val p = s.launchProfile()
                if (p == null) sendStatus(Protocol.STATUS_ERROR, "Add a camera app in Longshot on the phone")
                else switchTo(p)
            }
            else -> sendStatus(Protocol.STATUS_PAUSED, "Open a camera app on the phone")
        }
    }

    private fun switchTo(profile: CameraProfile) {
        activeProfileId = profile.id
        scope.launch { repo.update { it.copy(lastUsedProfileId = profile.id) } }
        sendConfig()
        val svc = service ?: run {
            sendStatus(Protocol.STATUS_ERROR, "Turn on Longshot in the phone's Accessibility settings")
            return
        }
        if (!power.isInteractive) {
            sendStatus(Protocol.STATUS_ERROR, "Phone screen is off. Wake it to open ${profile.label}")
            return
        }
        val locked = keyguard.isKeyguardLocked
        if (svc.launchCamera(profile.packageName, locked)) {
            sendStatus(Protocol.STATUS_INFO, if (locked) "Opening ${profile.label} (locked)..." else "Opening ${profile.label}...")
        } else {
            sendStatus(Protocol.STATUS_ERROR, "Could not open ${profile.label}")
        }
    }

    // ------------------------------------------------------------------ safety

    private data class Problem(val code: Int, val message: String)

    /** Why we may not capture or tap right now, or null if it's safe. */
    private fun blocker(): Problem? {
        val svc = service ?: return Problem(Protocol.STATUS_ERROR, "Turn on Longshot in Accessibility settings")
        if (!power.isInteractive) return Problem(Protocol.STATUS_ERROR, "Phone screen is off")
        val profile = activeProfile() ?: return Problem(Protocol.STATUS_ERROR, "No camera app set up in Longshot")
        val fg = svc.currentForeground() ?: rawForeground
        if (fg != profile.packageName) {
            if (keyguard.isKeyguardLocked) return Problem(Protocol.STATUS_ERROR, "Phone is locked")
            return Problem(Protocol.STATUS_PAUSED, "Paused: ${profile.label} is not in front")
        }
        return null
    }

    private fun report(p: Problem) {
        stopCapture()
        sendStatus(p.code, p.message)
    }

    // ------------------------------------------------------------------ preview frames

    private fun stopCapture() {
        live = false
        frameJob?.cancel()
        frameJob = null
        frameTimeoutJob?.cancel()
        frameInFlight = false
    }

    /** Capture one frame and send it. Only one frame is in flight; the next waits for the watch's ack. */
    private fun captureAndSend(review: Boolean) {
        if (frameInFlight) return
        val info = watch ?: return
        blocker()?.let { report(it); return }
        frameInFlight = true
        frameJob = scope.launch {
            val svc = service
            val profile = activeProfile()
            if (svc == null || profile == null) {
                frameInFlight = false
                return@launch
            }
            val shot = svc.screenshot()
            val bmp = shot.bitmap
            if (bmp == null) {
                frameInFlight = false
                report(Problem(Protocol.STATUS_ERROR, shot.error ?: "Screenshot failed"))
                return@launch
            }
            // Re-check after the (asynchronous) screenshot: never send another app's screen.
            blocker()?.let {
                bmp.recycle()
                frameInFlight = false
                report(it)
                return@launch
            }
            val s = settings
            val region = svc.previewRegion(profile, bmp.width, bmp.height)
            val rotation = svc.contentRotation()
            val frame = withContext(Dispatchers.Default) {
                try {
                    FrameEncoder.encode(bmp, region, rotation, info, s.fastPreview, s.contrast)
                } finally {
                    bmp.recycle()
                }
            }
            if (review) lastReview = frame
            sendFrame(frame, review)
        }
    }

    private suspend fun sendFrame(frame: EncodedFrame, review: Boolean) {
        val info = watch ?: return
        frameInFlight = true
        val id = ++frameId and 0xffffffffL
        val chunk = (info.inboxSize - CHUNK_OVERHEAD).coerceIn(64, 8000)
        val total = frame.data.size
        var offset = 0
        do {
            val end = minOf(offset + chunk, total)
            val msg = mutableMapOf<UInt, PebbleDictionaryItem>(
                Key.CMD to u8(Protocol.CMD_FRAME),
                Key.FRAME_ID to u32(id),
                Key.OFFSET to u32(offset.toLong()),
                Key.TOTAL to u32(total.toLong()),
                Key.DATA to bytes(frame.data.copyOfRange(offset, end)),
            )
            if (offset == 0) {
                msg[Key.WIDTH] = i32(frame.width)
                msg[Key.HEIGHT] = i32(frame.height)
                msg[Key.FORMAT] = u8(frame.format)
                msg[Key.FLAGS] = u8(if (review) Protocol.FRAME_FLAG_REVIEW else 0)
                msg[Key.REVIEW] = u8(settings.review.seconds)
            }
            val result = link.send(msg)
            if (result != WatchLink.Delivery.SENT) {
                Log.i(TAG, "frame send stopped: $result")
                frameInFlight = false
                live = false
                return
            }
            offset = end
        } while (offset < total)
        frameTimeoutJob?.cancel()
        frameTimeoutJob = scope.launch {
            delay(FRAME_ACK_TIMEOUT_MS)
            if (frameInFlight && frameId == id) {
                Log.i(TAG, "no ack for frame $id")
                frameInFlight = false
                live = false
            }
        }
    }

    private fun reviewLast() {
        val frame = lastReview ?: run {
            sendStatus(Protocol.STATUS_INFO, "No shot to review yet")
            return
        }
        if (watch == null) return
        stopCapture()
        frameJob = scope.launch { sendFrame(frame, review = true) }
    }

    // ------------------------------------------------------------------ shutter & taps

    private suspend fun shutter() {
        blocker()?.let {
            report(it)
            sendResult(false, it.message)
            return
        }
        val svc = service ?: return
        val profile = activeProfile() ?: return
        val outcome = svc.pressShutter(profile)
        sendResult(outcome.success, if (outcome.success) "Captured (${outcome.method})" else "Shutter failed: ${outcome.method}")
        if (outcome.success && settings.review != ReviewDuration.OFF) {
            stopCapture()
            delay(REVIEW_DELAY_MS)
            captureAndSend(review = true)
        }
    }

    private suspend fun customTap(index: Int) {
        blocker()?.let {
            report(it)
            sendResult(false, it.message)
            return
        }
        val svc = service ?: return
        val action = activeProfile()?.customActions?.getOrNull(index)
        val pos = action?.position
        if (pos == null) {
            sendResult(false, "${action?.name ?: "Action"} is not calibrated")
            return
        }
        val ok = svc.tap(pos)
        sendResult(ok, if (ok) action.name else "${action.name} failed")
    }

    // ------------------------------------------------------------------ messages to the watch

    private fun sendConfig() {
        if (!watchAppOpen) return
        val s = settings
        val p = activeProfile()
        val customs = p?.customActions.orEmpty().take(8)
        var flags = 0
        if (s.startLiveOnOpen) flags = flags or Protocol.CFG_FLAG_START_LIVE
        if (s.vibrateOnCapture) flags = flags or Protocol.CFG_FLAG_VIBRATE
        val msg = mapOf(
            Key.CMD to u8(Protocol.CMD_CONFIG),
            Key.BUTTONS to bytes(Protocol.encodeButtons(s.buttons, customs.size)),
            Key.MENU to bytes(Protocol.encodeMenu(s.menuFor(p), customs.size)),
            Key.NAMES to text(customs.joinToString("\n") { it.name.replace('\n', ' ').take(24) }, 190),
            Key.PROFILES to text(s.profiles.take(12).joinToString("\n") { it.label.replace('\n', ' ').take(28) }, 350),
            Key.TEXT to text(p?.label.orEmpty(), 38),
            Key.FLAGS to u8(flags),
            Key.CONTRAST to i32(s.contrast),
            Key.REVIEW to i32(s.review.seconds),
            Key.ARG to i32(s.profiles.indexOfFirst { it.id == p?.id }),
        )
        scope.launch { link.send(msg) }
    }

    private fun sendStatus(code: Int, message: String) {
        if (!watchAppOpen) return
        scope.launch {
            link.send(mapOf(Key.CMD to u8(Protocol.CMD_STATUS), Key.STATUS to u8(code), Key.TEXT to text(message, 96)))
        }
    }

    private fun sendResult(ok: Boolean, message: String) {
        if (!watchAppOpen) return
        scope.launch {
            link.send(mapOf(Key.CMD to u8(Protocol.CMD_RESULT), Key.ARG to i32(if (ok) 1 else 0), Key.TEXT to text(message, 56)))
        }
    }

    // ------------------------------------------------------------------ UI-driven actions

    enum class CalTarget { SHUTTER, REGION, ACTION }

    /** Opens the camera app and shows the calibration overlay. Returns an error message, or null. */
    fun calibrate(profileId: String, target: CalTarget, actionIndex: Int = -1): String? {
        val svc = service ?: return "Turn on the Longshot accessibility service first"
        val profile = settings.profile(profileId) ?: return "Unknown profile"
        if (!svc.launchCamera(profile.packageName, false)) return "Could not open ${profile.label}"
        calibrating = true
        scope.launch {
            delay(1500)
            val (mode, title) = when (target) {
                CalTarget.SHUTTER -> CalibrationOverlay.Mode.POINT to "Shutter button"
                CalTarget.REGION -> CalibrationOverlay.Mode.REGION to "Preview region"
                CalTarget.ACTION -> CalibrationOverlay.Mode.POINT to
                    (profile.customActions.getOrNull(actionIndex)?.name ?: "Tap action")
            }
            svc.showCalibration(mode, title) { result ->
                calibrating = false
                scope.launch {
                    when (result) {
                        is CalibrationOverlay.Result.Point -> repo.updateProfile(profileId) { p ->
                            if (target == CalTarget.SHUTTER) p.copy(shutterTap = result.point)
                            else p.copy(customActions = p.customActions.mapIndexed { i, a ->
                                if (i == actionIndex) a.copy(position = result.point) else a
                            })
                        }
                        is CalibrationOverlay.Result.Region -> repo.updateProfile(profileId) {
                            it.copy(regionMode = RegionMode.CUSTOM, customRegion = result.rect)
                        }
                        null -> Unit
                    }
                    svc.bringLongshotToFront()
                }
            }
        }
        return null
    }

    /** Opens the camera app, presses the shutter (or a custom tap) and toasts the result. */
    fun test(profileId: String, actionIndex: Int = -1): String? {
        val svc = service ?: return "Turn on the Longshot accessibility service first"
        val profile = settings.profile(profileId) ?: return "Unknown profile"
        if (!svc.launchCamera(profile.packageName, false)) return "Could not open ${profile.label}"
        scope.launch {
            delay(2000)
            val fg = svc.currentForeground()
            val message = if (fg != profile.packageName) {
                "Test skipped: ${profile.label} is not in front"
            } else if (actionIndex < 0) {
                val o = svc.pressShutter(profile)
                if (o.success) "Shutter pressed via ${o.method}" else "Shutter failed: ${o.method}"
            } else {
                val a = profile.customActions.getOrNull(actionIndex)
                val ok = a?.position?.let { svc.tap(it) } == true
                if (ok) "Tapped ${a.name}" else "${a?.name ?: "Action"} is not calibrated"
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
        return null
    }

    /** Status screen: try to open the watch app. */
    fun openWatchApp() = scope.launch {
        val ok = link.startApp()
        Toast.makeText(context, if (ok) "Opening Longshot on the watch" else "Could not reach the watch app", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "LongshotEngine"
        private const val DEBOUNCE_MS = 1500L
        private const val FRAME_ACK_TIMEOUT_MS = 10_000L
        private const val REVIEW_DELAY_MS = 700L
        /** Dictionary header + the other tuples in a frame chunk. */
        private const val CHUNK_OVERHEAD = 120
    }
}
