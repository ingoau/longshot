package au.ingo.longshot.data

import kotlinx.serialization.Serializable

/** A point as a fraction (0..1) of the screen's width and height in natural (portrait) orientation. */
@Serializable
data class NormPoint(val x: Float, val y: Float)

/** A rectangle as fractions (0..1) of the screen's width and height. */
@Serializable
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    companion object {
        val FULL = NormRect(0f, 0f, 1f, 1f)
    }
}

@Serializable
enum class ShutterMethod(val label: String) {
    AUTO("Auto (button → tap → headset key)"),
    NODE("Force: find shutter button"),
    TAP("Force: calibrated tap"),
    HEADSET_HOOK("Force: headset key"),
}

@Serializable
enum class RegionMode { AUTO, CUSTOM }

/** What a watch button does. Custom tap actions are referenced by index into the active profile. */
@Serializable
data class ButtonAction(val kind: Kind, val index: Int = 0) {
    @Serializable
    enum class Kind { NONE, PREVIEW, TOGGLE_LIVE, SHUTTER, TIMER_PICKER, MENU, CUSTOM_TAP }

    val label: String
        get() = when (kind) {
            Kind.NONE -> "Nothing"
            Kind.PREVIEW -> "Preview (one frame)"
            Kind.TOGGLE_LIVE -> "Toggle live preview"
            Kind.SHUTTER -> "Shutter"
            Kind.TIMER_PICKER -> "Self-timer picker"
            Kind.MENU -> "Open menu"
            Kind.CUSTOM_TAP -> "Custom tap action ${index + 1}"
        }

    companion object {
        val NONE = ButtonAction(Kind.NONE)
        val PREVIEW = ButtonAction(Kind.PREVIEW)
        val TOGGLE_LIVE = ButtonAction(Kind.TOGGLE_LIVE)
        val SHUTTER = ButtonAction(Kind.SHUTTER)
        val TIMER_PICKER = ButtonAction(Kind.TIMER_PICKER)
        val MENU = ButtonAction(Kind.MENU)
        fun custom(i: Int) = ButtonAction(Kind.CUSTOM_TAP, i)
        val ALL_FIXED = listOf(NONE, PREVIEW, TOGGLE_LIVE, SHUTTER, TIMER_PICKER, MENU)
        const val MAX_CUSTOM = 8
    }
}

@Serializable
data class ButtonMapping(
    val upShort: ButtonAction = ButtonAction.PREVIEW,
    val upLong: ButtonAction = ButtonAction.TOGGLE_LIVE,
    val selectShort: ButtonAction = ButtonAction.SHUTTER,
    val selectLong: ButtonAction = ButtonAction.TIMER_PICKER,
    val downShort: ButtonAction = ButtonAction.MENU,
    val downLong: ButtonAction = ButtonAction.NONE,
) {
    fun asList() = listOf(upShort, upLong, selectShort, selectLong, downShort, downLong)

    fun with(slot: Int, action: ButtonAction) = when (slot) {
        0 -> copy(upShort = action)
        1 -> copy(upLong = action)
        2 -> copy(selectShort = action)
        3 -> copy(selectLong = action)
        4 -> copy(downShort = action)
        else -> copy(downLong = action)
    }

    companion object {
        val SLOT_LABELS = listOf("Up (short)", "Up (long)", "Select (short)", "Select (long)", "Down (short)", "Down (long)")
    }
}

@Serializable
enum class MenuItem(val label: String) {
    SELF_TIMER("Self-timer"),
    LIVE_PREVIEW("Live preview on/off"),
    CUSTOM_ACTIONS("Custom tap actions"),
    CONTRAST("Contrast"),
    REVIEW_LAST("Review last shot"),
    SWITCH_CAMERA("Switch camera app"),
}

@Serializable
data class MenuEntry(val item: MenuItem, val visible: Boolean = true)

val DEFAULT_MENU: List<MenuEntry> = MenuItem.entries.map { MenuEntry(it) }

/** Ensures every menu item appears exactly once (e.g. after an upgrade adds new items). */
fun List<MenuEntry>.normalized(): List<MenuEntry> {
    val seen = mutableSetOf<MenuItem>()
    val out = filter { seen.add(it.item) }.toMutableList()
    MenuItem.entries.filter { it !in seen }.forEach { out += MenuEntry(it) }
    return out
}

@Serializable
data class TapAction(val name: String, val position: NormPoint? = null)

@Serializable
data class CameraProfile(
    val id: String,
    val packageName: String,
    val label: String,
    val linkWatchApp: Boolean = true,
    val shutterMethod: ShutterMethod = ShutterMethod.AUTO,
    val shutterTap: NormPoint? = null,
    val regionMode: RegionMode = RegionMode.AUTO,
    val customRegion: NormRect? = null,
    val customActions: List<TapAction> = emptyList(),
    /** null = inherit the global default menu order. */
    val menuOrder: List<MenuEntry>? = null,
) {
    fun resetToDefaults() = CameraProfile(id = id, packageName = packageName, label = label)
}

@Serializable
enum class ReviewDuration(val seconds: Int, val label: String) {
    OFF(0, "Off"), TWO(2, "2 seconds"), FIVE(5, "5 seconds")
}

@Serializable
data class AppSettings(
    val startLiveOnOpen: Boolean = false,
    val fastPreview: Boolean = false,
    /** Contrast in percent, 50..200; 100 = unchanged. */
    val contrast: Int = 100,
    val review: ReviewDuration = ReviewDuration.TWO,
    val vibrateOnCapture: Boolean = true,
    val watchCanLaunchCamera: Boolean = true,
    val buttons: ButtonMapping = ButtonMapping(),
    val menuOrder: List<MenuEntry> = DEFAULT_MENU,
    val profiles: List<CameraProfile> = emptyList(),
    val defaultProfileId: String? = null,
    val lastUsedProfileId: String? = null,
    /** Epoch millis when the watch app last said hello (status screen). */
    val watchAppLastSeen: Long = 0,
    val watchPlatform: String? = null,
) {
    fun profile(id: String?) = profiles.firstOrNull { it.id == id }
    fun profileForPackage(pkg: String?) = profiles.firstOrNull { it.packageName == pkg }
    fun launchProfile(): CameraProfile? =
        profile(defaultProfileId) ?: profile(lastUsedProfileId) ?: profiles.firstOrNull()
    fun menuFor(profile: CameraProfile?): List<MenuEntry> = (profile?.menuOrder ?: menuOrder).normalized()
}
