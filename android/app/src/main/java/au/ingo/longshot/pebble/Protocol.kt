package au.ingo.longshot.pebble

import au.ingo.longshot.data.ButtonAction
import au.ingo.longshot.data.ButtonMapping
import au.ingo.longshot.data.MenuEntry
import au.ingo.longshot.data.MenuItem
import java.util.UUID

/** AppMessage protocol shared with the watch app (pebble/src/c/longshot.h). Keep both in sync. */
object Protocol {
    val APP_UUID: UUID = UUID.fromString("1192de13-2a74-4b32-b8de-08fe02557416")

    // Message keys (pebble/package.json messageKeys)
    object Key {
        const val CMD = 1u
        const val ARG = 2u
        const val TEXT = 3u
        const val DATA = 4u
        const val OFFSET = 5u
        const val TOTAL = 6u
        const val WIDTH = 7u
        const val HEIGHT = 8u
        const val FORMAT = 9u
        const val FRAME_ID = 10u
        const val FLAGS = 11u
        const val BUTTONS = 12u
        const val MENU = 13u
        const val NAMES = 14u
        const val PROFILES = 15u
        const val CONTRAST = 16u
        const val REVIEW = 17u
        const val INBOX = 18u
        const val STATUS = 19u
        const val ROUND = 20u
        const val COLOR = 21u
    }

    // Watch -> phone
    const val CMD_HELLO = 1
    const val CMD_REQ_FRAME = 2
    const val CMD_FRAME_ACK = 3
    const val CMD_SHUTTER = 4
    const val CMD_TAP = 5
    const val CMD_STOP = 6
    const val CMD_CONTRAST = 7
    const val CMD_SWITCH = 8
    const val CMD_REVIEW_LAST = 9

    // Phone -> watch
    const val CMD_CONFIG = 20
    const val CMD_FRAME = 21
    const val CMD_STATUS = 22
    const val CMD_RESULT = 23

    const val STATUS_OK = 0
    const val STATUS_INFO = 1
    const val STATUS_ERROR = 2
    const val STATUS_PAUSED = 3

    const val CFG_FLAG_START_LIVE = 0x01
    const val CFG_FLAG_VIBRATE = 0x02

    const val FRAME_FLAG_REVIEW = 0x01

    const val FORMAT_1BIT = 0
    const val FORMAT_8BIT = 1

    private const val ACT_NONE = 0
    private const val ACT_PREVIEW = 1
    private const val ACT_TOGGLE_LIVE = 2
    private const val ACT_SHUTTER = 3
    private const val ACT_TIMER_PICKER = 4
    private const val ACT_MENU = 5
    private const val ACT_CUSTOM_BASE = 16

    fun encodeAction(a: ButtonAction): Byte = when (a.kind) {
        ButtonAction.Kind.NONE -> ACT_NONE
        ButtonAction.Kind.PREVIEW -> ACT_PREVIEW
        ButtonAction.Kind.TOGGLE_LIVE -> ACT_TOGGLE_LIVE
        ButtonAction.Kind.SHUTTER -> ACT_SHUTTER
        ButtonAction.Kind.TIMER_PICKER -> ACT_TIMER_PICKER
        ButtonAction.Kind.MENU -> ACT_MENU
        ButtonAction.Kind.CUSTOM_TAP -> ACT_CUSTOM_BASE + a.index
    }.toByte()

    /** Buttons whose custom action doesn't exist in this profile are sent as "nothing". */
    fun encodeButtons(m: ButtonMapping, customCount: Int): ByteArray = m.asList().map {
        if (it.kind == ButtonAction.Kind.CUSTOM_TAP && it.index >= customCount) encodeAction(ButtonAction.NONE) else encodeAction(it)
    }.toByteArray()

    fun encodeMenu(entries: List<MenuEntry>, customCount: Int): ByteArray = entries
        .filter { it.visible }
        .filter { it.item != MenuItem.CUSTOM_ACTIONS || customCount > 0 }
        .map {
            when (it.item) {
                MenuItem.SELF_TIMER -> 1
                MenuItem.LIVE_PREVIEW -> 2
                MenuItem.CUSTOM_ACTIONS -> 3
                MenuItem.CONTRAST -> 4
                MenuItem.REVIEW_LAST -> 5
                MenuItem.SWITCH_CAMERA -> 6
            }.toByte()
        }.toByteArray()
}
