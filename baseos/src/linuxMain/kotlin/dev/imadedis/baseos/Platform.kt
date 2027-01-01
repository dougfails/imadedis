package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.library.Esde
import dev.imadedis.library.EsdeTables
import dev.imadedis.library.Game
import dev.imadedis.library.Library

/**
 * What differs between the two Linux builds of the front end: BaseOS on the RG SP (the card, the
 * Mali's own EGL, /dev/input, RetroArch exec'd in place) and the desktop (an SDL window, SDL
 * controllers, emulators started by ES-DE's commands while IMadeDis waits). Everything else -
 * shelves, menus, Shelf Life, IMadeDis Web, the scraper - is shared (linuxMain).
 */
expect object Platform {
    /** "BaseOS" or "Linux", for the log and IMadeDis Web. */
    val name: String
    /** The layout's size in layout pixels (BaseOS 720 x 480; desktop 480 high, as wide as the window's shape). Valid after [openScreen]. */
    val layoutW: Int
    val layoutH: Int
    /** IMadeDis's assets (shells, boards, fonts, web page, ES-DE tables). */
    val assets: String
    /** IMadeDis's log (the card root on BaseOS; the cache folder on desktop). */
    val logPath: String
    /** Passwords (IMadeDis Web, the ScreenScraper account): BaseOS's /data partition, not the card; desktop ~/.config/imadedis (owner only). */
    val secrets: File
    /** The disk store for drawn carts. */
    val cache: File
    /** Where IMadeDis/ (settings, play log, own media) lives: IMadeDisData(dataBase). */
    val dataBase: File
    /** Where ES-DE/ lives: Esde(esdeBase). */
    val esdeBase: File
    /** The root other front ends' folders hang off (the card on BaseOS, the home folder on desktop). */
    val storage: File
    /** Games folders to try when none is chosen, in order. */
    val gamesCandidates: List<File>
    /** The screen to draw on (opens it). */
    fun openScreen(): Screen
    /** The controls. */
    fun openInput(): InputSource
    /** After a crash in the front end: BaseOS waits (it restarts the front end), the desktop exits. */
    fun failed()
    /** Start Menu > Exit IMadeDis (desktop only; BaseOS is the device's front end). */
    fun exitApp()
    /** Ends and starts again (a setting that needs a fresh start). */
    fun restart()
    /** For a bug report: the platform line, the device line, then anything else worth a line. */
    fun reportFacts(): List<Pair<String, String>>

    /** The updater: the end of this build's file name in a release ("-RG-SP-BaseOS.zip", "-x86_64.AppImage"). */
    val updateSuffix: String
    /** Where to download an update (beside what it replaces), or null when this copy can't update itself (desktop not run as an AppImage). */
    fun updateDir(): File?
    /** Puts a checked download in place; an error text, or null when done (then [restartUpdated]). */
    fun installUpdate(file: File): String?
    /** Starts the new version. */
    fun restartUpdated()
}

/** Runs before IMadeDis exits on its own (desktop: Exit, the window closed) - the last sync. */
var beforeExit: () -> Unit = {}

/** A GL ES 2 surface: its size in real pixels, showing a frame, letting go of it. */
interface Screen {
    val pixelW: Int
    val pixelH: Int
    fun swap()
    fun release()
    /** A game is starting beside IMadeDis (desktop): step out of its way. */
    fun hide() {}
    /** Back from the game: in front again. */
    fun show() {}
    /** Desktop: keep the system from dimming / sleeping the screen (the screensaver plays) or let it (the rest of the time). */
    fun keepAwake(on: Boolean) {}
}

/** Where button presses come from (evdev on BaseOS, SDL on desktop). */
interface InputSource {
    fun poll(): List<Input.Button>
    val released: List<Input.Button>
    fun close()
    /** Mouse and touch since the last poll, in layout pixels (desktop). */
    val pointer: List<Pointer> get() = emptyList()
    /** Text typed on a real keyboard since the last poll, while [textMode] is on (desktop). */
    val typed: String get() = ""
    /** On while the on-screen keyboard shows: printable keys type instead of pressing buttons. */
    var textMode: Boolean
        get() = false
        set(_) {}
    /** False while another window has the focus (desktop: the emulator's window came up). */
    val focused: Boolean get() = true
    /** The keyboard's keys for each button, changeable (desktop); null where there is no keyboard. */
    val keys: KeyMap? get() = null
    /** Buttons the last poll got from a keyboard key (desktop), not a controller or the mouse. */
    val fromKeyboard: Set<Input.Button> get() = emptySet()
}

/** A mouse (or touch) event in layout pixels. Touch taps arrive as LEFT without hovering. */
class Pointer(val kind: Kind, val x: Float, val y: Float, val wheel: Int = 0, val touch: Boolean = false) {
    enum class Kind { MOVE, LEFT, LEFT_UP, RIGHT, RIGHT_UP, MIDDLE, BACK, FORWARD, WHEEL }
}

/** Keyboard keys per button, by the keys' names ("Return", "Space", "X" ...). */
interface KeyMap {
    /** The buttons a key can be given to, in the order the Keyboard keys page lists them. */
    val buttons: List<Input.Button>
    fun current(): Map<Input.Button, List<String>>
    fun defaults(): Map<Input.Button, List<String>>
    /** Uses these keys (from settings.json); buttons left out keep their standard keys. */
    fun use(map: Map<Input.Button, List<String>>)
    /** The next key pressed goes to `done` (its name) instead of pressing a button; a controller button cancels (null). */
    fun capture(done: (String?) -> Unit)
    fun cancelCapture()
}

/** The controls, as the front end sees them: presses with a held d-pad repeated, releases (for hold B). */
class Input(private val src: InputSource = Platform.openInput()) {
    enum class Button { LEFT, RIGHT, UP, DOWN, A, B, X, Y, L1, R1, L2, R2, SELECT, START, MENU, POWER, VOL_UP, VOL_DOWN }
    fun poll() = src.poll()
    val released get() = src.released
    val pointer get() = src.pointer
    val typed get() = src.typed
    var textMode
        get() = src.textMode
        set(v) { src.textMode = v }
    val keys get() = src.keys
    val fromKeyboard get() = src.fromKeyboard
    val focused get() = src.focused
    fun close() = src.close()
}

/** Minutes the lid may stay closed before the RG SP powers off (Fragile's choices). */
val LID_MINUTES = listOf(1, 3, 5, 10, 15, 30)
/** "Nothing pressed: power off after" (0 = never): the screen goes dark then, and it powers off a minute later. */
val IDLE_MINUTES = listOf(0, 5, 10, 15, 30, 60)
const val IDLE_DEFAULT = 10
fun idleOffMinutes(settings: dev.imadedis.json.JSONObject): Int = settings.optInt("idleOffMin", IDLE_DEFAULT).takeIf { it in IDLE_MINUTES } ?: IDLE_DEFAULT
/** Volume steps in the Sounds page: off and ten levels. */
const val VOLUME_STEP = 10

/** Device duties: backlight, battery, lid, Wi-Fi, SSH, boot logo, power. The desktop has only the battery (a laptop or a Deck). */
expect class Device(card: File, data: IMadeDisData) {
    fun brightness(): Int
    fun lidOffMinutes(): Int
    fun lidClosed(): Boolean
    fun battery(): Pair<Int, Boolean>?
    fun setBacklight(step: Int)
    fun wifi(on: Boolean)
    fun ssh(on: Boolean)
    fun bootLogos(): Pair<ByteArray?, ByteArray?>?
    fun setBootLogo(bytes: ByteArray?): Boolean
    fun powerOff(sounds: Sounds? = null)
}

/**
 * Starting games. BaseOS: RetroArch exec'd in place of IMadeDis (does not return when it works).
 * Desktop: the system's emulator command (ES-DE's), started beside IMadeDis; [launch] returns
 * null once it is running and `onEnd` is called (on the main loop) when it has exited.
 */
expect class RetroArch(card: File, data: IMadeDisData, shelf: ShelfStore) {
    /** The library and ES-DE's tables (the desktop picks the system's command from them). */
    fun attach(library: Library, tables: EsdeTables, esde: Esde)
    /** The emulator choices for a system, the system's own first (BaseOS: cores; desktop: ES-DE's labelled commands that are installed). */
    fun cores(system: String): List<String>
    /** The game field holding its own choice ("core" on BaseOS, ES-DE's "altemulator" on desktop). */
    val choiceField: String
    /** Starts the game. null = started (BaseOS never gets here: RetroArch replaced IMadeDis); else why not. */
    fun launch(g: Game, release: () -> Unit): String?
    /** BaseOS: the session that ended before this start (IMadeDis was started again after it). */
    fun returned(): JSONObject?
    /** Desktop: a game started by [launch] is still running. */
    val running: Boolean
    /** Desktop: once the game has ended, its session (recorded like [returned]; "error" = why it failed), else null. */
    fun poll(): JSONObject?
}

/** The volume level IMadeDis shows (BaseOS sets the mixer; the desktop leaves it to the system). */
expect class Volume(data: IMadeDisData, card: File) {
    fun level(): Int
    fun set(level: Int)
    fun step(dir: Int): Int
    /** The level IMadeDis's own sounds play at (BaseOS: the volume itself; desktop: full, the system volume applies). */
    val soundsGain: Int
}

/** Wi-Fi: the networks and the connection (BaseOS through wpa_cli; the desktop reports its address only). */
expect object Wifi {
    class Network { val ssid: String; val signal: Int; val secured: Boolean }
    class Status { val ssid: String?; val ip: String?; val state: String? }
    fun status(): Status
    fun scan(): List<Network>
    fun known(): Map<String, Int>
    fun join(ssid: String, password: String?): Boolean
}

/** One decoded video picture: RGBA, w x h, already at the size it is shown (or smaller); `aspect` = its shape on screen. */
class VideoFrame(val w: Int, val h: Int, val rgba: ByteArray, val aspect: Float)

/**
 * Screensaver videos. Desktop: FFmpeg on a thread of its own, pictures handed over as they fall
 * due, sound into IMadeDis's mixer. BaseOS: none (no decoder on the RG SP; no screensaver there).
 */
expect class VideoPlayer() {
    /** Whether this build plays videos at all. */
    val available: Boolean
    /** Starts `path`, pictures at most maxW x maxH; `sound` != null plays its audio there. False = it can't be played. */
    fun open(path: String, maxW: Int, maxH: Int, sound: Sounds?): Boolean
    /** The picture due `aheadMs` from now (when the frame being drawn reaches the screen), or null while the last one is still current. */
    fun frame(aheadMs: Double): VideoFrame?
    /** A picture shown and done with: its buffer can be filled again. */
    fun recycle(f: VideoFrame)
    /** Played to the end (or failed part-way). */
    val ended: Boolean
    fun close()
}
