package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.i18n.tr
import dev.imadedis.library.Esde
import dev.imadedis.library.EsdeTables
import dev.imadedis.library.Game
import dev.imadedis.library.Launch
import dev.imadedis.library.LaunchError
import dev.imadedis.library.Library
import dev.imadedis.library.UnixFindRules
import dev.imadedis.library.UnixLaunch
import kotlinx.cinterop.*
import platform.posix.*

/**
 * IMadeDis for desktop Linux (Steam Deck in Desktop or Game Mode, Fedora ...): the BaseOS front end
 * on SDL2 (window, GL ES 2 context, controllers, keyboard), found with dlopen like everything else.
 * Data in ~/IMadeDis, or in an IMadeDis folder beside the AppImage for a portable setup; ES-DE's
 * ~/ES-DE and EmuDeck's ~/Emulation/roms are read as they are.
 */
fun main(args: Array<String>) {
    // the libraries IMadeDis brings (PDFium, libjpeg-turbo): lib/ beside the program, or usr/lib in the AppImage
    if (env("IMADEDIS_LIB") == null) listOf(File(exeDir, "lib"), File(exeDir, "../lib")).firstOrNull { File(it, "libpdfium.so").isFile }
        ?.let { setenv("IMADEDIS_LIB", it.path, 1) }
    if (!onlyCopy()) { Log.i("IMadeDis is already running: this copy ends"); return }
    runApp()
}

/**
 * One IMadeDis at a time: a second start (Steam's Play pressed twice, a desktop icon while it runs)
 * ends at once. A lock on a file in the cache folder, closed on exec so emulators don't hold it.
 */
private fun onlyCopy(): Boolean {
    val f = File(Platform.cache, "running.lock").also { it.parentFile?.mkdirs() }
    val fd = open(f.path, O_RDWR or O_CREAT or O_CLOEXEC, 0x1a4)
    if (fd < 0) return true // can't tell: carry on
    return lockf(fd, F_TLOCK, 0) == 0 // kept open (and locked) until the process ends
}

/** Leaving: SDL shut down properly (controllers let go) before the process ends. */
fun desktopExit(code: Int): Nothing { try { beforeExit() } catch (_: Throwable) {}; try { Sdl.quit() } catch (_: Throwable) {}; exit(code); throw IllegalStateException() }

private fun env(n: String) = getenv(n)?.toKString()?.ifEmpty { null }

/** The folder this program sits in (the AppImage's own folder when packaged). */
private val exeDir: File by lazy {
    memScoped {
        val buf = allocArray<ByteVar>(4096)
        val n = readlink("/proc/self/exe", buf, 4095u).toInt()
        if (n > 0) { buf[n] = 0; File(buf.toKString()).parentFile ?: File(".") } else File(".")
    }
}

actual object Platform {
    actual val name = "Linux"
    private var w = 768
    private var h = 480
    actual val layoutW get() = w
    actual val layoutH get() = h
    private val home = File(env("HOME") ?: ".")
    /** IMADEDIS_ASSETS, else assets/ beside the program (the AppImage's usr/share/imadedis/assets). */
    actual val assets: String = env("IMADEDIS_ASSETS") ?: listOf(File(exeDir, "assets"), File(exeDir, "../share/imadedis/assets"))
        .firstOrNull { it.isDirectory }?.path ?: File(exeDir, "assets").path
    /** Portable: an IMadeDis folder beside the AppImage (APPIMAGE is the AppImage's own path) keeps everything there. */
    private val portable: File? = env("APPIMAGE")?.let { File(it).parentFile }?.takeIf { File(it, "IMadeDis").isDirectory }
    actual val dataBase get() = portable ?: home
    actual val cache = File(env("XDG_CACHE_HOME") ?: "${home.path}/.cache", "imadedis")
    actual val secrets: File get() = File(env("XDG_CONFIG_HOME") ?: "${home.path}/.config", "imadedis").also {
        if (!it.isDirectory) { it.mkdirs(); platform.posix.chmod(it.path, "700".toUInt(8)) }
    }
    actual val logPath: String get() = File(cache, "imadedis.log").also { it.parentFile?.mkdirs() }.path
    actual val esdeBase get() = home
    actual val storage get() = home
    actual val gamesCandidates get() = listOf("Emulation/roms", "ROMs", "Roms", "roms", "Games").map { File(home, it) }

    actual fun reportFacts(): List<Pair<String, String>> = listOfNotNull(
        "Platform" to "Linux: " + (osPrettyName() ?: "unknown"),
        "Device" to listOfNotNull(readSmall("/sys/class/dmi/id/sys_vendor"), readSmall("/sys/class/dmi/id/product_name")).joinToString(" ").ifEmpty { "unknown" },
        readSmall("/proc/sys/kernel/osrelease")?.let { "Kernel" to it },
        "Session" to listOfNotNull(env("XDG_CURRENT_DESKTOP"), env("XDG_SESSION_TYPE")).joinToString(", ").ifEmpty { "unknown" },
        "Package" to (if (env("APPIMAGE") != null) "AppImage" + (if (portable != null) " (portable)" else "") else "folder"),
        (if (env("SteamAppId") != null || env("SteamGameId") != null) "Started by" to "Steam" else null),
    )

    actual fun openScreen(): Screen = SdlScreen().also { s ->
        // 480 layout pixels high, as wide as the window's shape: the shelf is laid out as on the RG SP and scaled up
        h = 480; w = (480f * s.pixelW / s.pixelH).toInt()
    }
    actual fun openInput(): InputSource = SdlInput
    actual fun failed() { exit(1) }
    actual fun exitApp() { desktopExit(0) }
    actual val updateSuffix = "-x86_64.AppImage"
    /** Beside the running AppImage (so the new one can be renamed over it), when that folder can be written. */
    actual fun updateDir(): File? {
        val img = env("APPIMAGE")?.takeIf { it.isNotEmpty() } ?: return null
        val dir = File(img).parentFile ?: return null
        return dir.takeIf { access(it.path, W_OK) == 0 }
    }
    /** The new AppImage takes the running one's name (Steam shortcuts and menu entries keep working). */
    actual fun installUpdate(file: File): String? {
        val img = env("APPIMAGE") ?: return "not an AppImage"
        chmod(file.path, "755".toInt(8).convert())
        if (!file.renameTo(File(img))) { file.delete(); return "can't replace $img" }
        Log.i("update: ${file.name} -> $img")
        return null
    }
    actual fun restartUpdated() {
        val img = env("APPIMAGE") ?: return restart()
        try { Sdl.quit() } catch (_: Throwable) {}
        memScoped {
            val argv = allocArray<CPointerVar<ByteVar>>(2)
            argv[0] = img.cstr.ptr; argv[1] = null
            execv(img, argv)
        }
        exit(0)
    }

    /** Runs this program again in place (same process, so Steam still sees the game running). */
    actual fun restart() {
        try { Sdl.quit() } catch (_: Throwable) {}
        memScoped {
            val argv = allocArray<CPointerVar<ByteVar>>(2)
            argv[0] = "/proc/self/exe".cstr.ptr; argv[1] = null
            execv("/proc/self/exe", argv)
        }
        exit(0) // exec failed
    }
}

// ---------------------------------------------------------------- SDL2 by dlopen
internal object Sdl {
    val lib = Lib("libSDL2-2.0.so.0")
    val init = lib.fn<(UInt) -> Int>("SDL_Init")
    val getError = lib.fn<() -> CPointer<ByteVar>?>("SDL_GetError")
    val quit = lib.fn<() -> Unit>("SDL_Quit")
    val enableScreenSaver = lib.fn<() -> Unit>("SDL_EnableScreenSaver")
    val disableScreenSaver = lib.fn<() -> Unit>("SDL_DisableScreenSaver")
    val glSetAttribute = lib.fn<(Int, Int) -> Int>("SDL_GL_SetAttribute")
    val createWindow = lib.fn<(CPointer<ByteVar>?, Int, Int, Int, Int, UInt) -> COpaquePointer?>("SDL_CreateWindow")
    val glCreateContext = lib.fn<(COpaquePointer?) -> COpaquePointer?>("SDL_GL_CreateContext")
    val glSetSwapInterval = lib.fn<(Int) -> Int>("SDL_GL_SetSwapInterval")
    val glGetDrawableSize = lib.fn<(COpaquePointer?, CPointer<IntVar>?, CPointer<IntVar>?) -> Unit>("SDL_GL_GetDrawableSize")
    val glSwapWindow = lib.fn<(COpaquePointer?) -> Unit>("SDL_GL_SwapWindow")
    val glDeleteContext = lib.fn<(COpaquePointer?) -> Unit>("SDL_GL_DeleteContext")
    val destroyWindow = lib.fn<(COpaquePointer?) -> Unit>("SDL_DestroyWindow")
    val pollEvent = lib.fn<(COpaquePointer?) -> Int>("SDL_PollEvent")
    val controllerOpen = lib.fn<(Int) -> COpaquePointer?>("SDL_GameControllerOpen")
    val isGameController = lib.fn<(Int) -> Int>("SDL_IsGameController")
    val showCursor = lib.fn<(Int) -> Int>("SDL_ShowCursor")
    val setHint = lib.fn<(CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>("SDL_SetHint")
    val minimizeWindow = lib.fn<(COpaquePointer?) -> Unit>("SDL_MinimizeWindow")
    val restoreWindow = lib.fn<(COpaquePointer?) -> Unit>("SDL_RestoreWindow")
    val raiseWindow = lib.fn<(COpaquePointer?) -> Unit>("SDL_RaiseWindow")
    val currentVideoDriver = lib.fn<() -> CPointer<ByteVar>?>("SDL_GetCurrentVideoDriver")
    val getWindowFlags = lib.fn<(COpaquePointer?) -> UInt>("SDL_GetWindowFlags")
    val getWindowSize = lib.fn<(COpaquePointer?, CPointer<IntVar>?, CPointer<IntVar>?) -> Unit>("SDL_GetWindowSize")
    val getKeyName = lib.fn<(Int) -> CPointer<ByteVar>?>("SDL_GetKeyName")
    val getKeyFromName = lib.fn<(CPointer<ByteVar>?) -> Int>("SDL_GetKeyFromName")
    val pushEvent = lib.fn<(COpaquePointer?) -> Int>("SDL_PushEvent")
    /** The window, once SdlScreen made it (mouse positions are in its coordinates). */
    var window: COpaquePointer? = null
    fun error() = getError()?.toKString() ?: "?"
}

/** A GL ES 2 window: fullscreen (IMADEDIS_WINDOWED=1 for a 1280 x 800 window while developing). */
class SdlScreen : Screen {
    private val win: COpaquePointer
    private val ctx: COpaquePointer
    override val pixelW: Int
    override val pixelH: Int

    init {
        memScoped {
            // the X11 compositor (KWin in the Deck's Desktop Mode) steps aside for the fullscreen window: through it, video
            // frames reached the screen unevenly (tested 2026-12-10: smoother with this). ES-DE's DisableComposition, which
            // it leaves off; IMADEDIS_BYPASS_COMPOSITOR=0 goes back to composited if a driver misbehaves on the way back to the desktop
            Sdl.setHint("SDL_VIDEO_X11_NET_WM_BYPASS_COMPOSITOR".cstr.ptr, (if (getenv("IMADEDIS_BYPASS_COMPOSITOR")?.toKString() == "0") "0" else "1").cstr.ptr)
            // let the system dim and sleep the screen as usual (SDL blocks it by default); the screensaver blocks it while it plays
            Sdl.setHint("SDL_VIDEO_ALLOW_SCREENSAVER".cstr.ptr, "1".cstr.ptr)
            check(Sdl.init(0x20u or 0x2000u or 0x4000u) == 0) { "SDL_Init: ${Sdl.error()}" } // VIDEO | GAMECONTROLLER | EVENTS
            Sdl.glSetAttribute(21, 4)  // SDL_GL_CONTEXT_PROFILE_MASK = ES
            Sdl.glSetAttribute(17, 2)  // MAJOR 2
            Sdl.glSetAttribute(18, 0)  // MINOR 0
            Sdl.glSetAttribute(5, 1)   // DOUBLEBUFFER
            val windowed = getenv("IMADEDIS_WINDOWED")?.toKString() == "1"
            // OPENGL (0x2) | SHOWN (0x4) | ALLOW_HIGHDPI (0x2000), fullscreen desktop (0x1001) unless windowed
            val flags = 0x2u or 0x4u or 0x2000u or (if (windowed) 0x20u else 0x1001u)
            win = Sdl.createWindow("IMadeDis".cstr.ptr, 0x2FFF0000, 0x2FFF0000, 1280, 800, flags) ?: error("SDL_CreateWindow: ${Sdl.error()}")
            Sdl.window = win
            ctx = Sdl.glCreateContext(win) ?: error("SDL_GL_CreateContext: ${Sdl.error()}")
            Sdl.glSetSwapInterval(1)
            Sdl.showCursor(0)
            val pw = alloc<IntVar>(); val ph = alloc<IntVar>()
            Sdl.glGetDrawableSize(win, pw.ptr, ph.ptr)
            pixelW = pw.value; pixelH = ph.value
        }
        Log.i("SDL window ${pixelW}x$pixelH, video driver ${Sdl.currentVideoDriver()?.toKString()}, flags 0x${Sdl.getWindowFlags(win).toString(16)}")
    }

    override fun swap() = Sdl.glSwapWindow(win)
    /** Out of the game's way: minimised (KDE, GNOME); Game Mode's gamescope shows the newest window anyway. */
    override fun hide() { Sdl.minimizeWindow(win) }
    override fun show() { Sdl.restoreWindow(win); Sdl.raiseWindow(win) }
    override fun release() { Sdl.glDeleteContext(ctx); Sdl.destroyWindow(win) }
    override fun keepAwake(on: Boolean) { if (on) Sdl.disableScreenSaver() else Sdl.enableScreenSaver() }
}

/**
 * Controllers (SDL's game controller layout: the Deck's own pad through Steam Input, Xbox and
 * PlayStation pads ...), the keyboard (keys changeable: Controls > Keyboard keys) and the mouse.
 * The left stick works as the d-pad, triggers as L2 / R2. A held direction repeats (after 400 ms,
 * every 75 ms) as on BaseOS and Android. Mouse and touch go to [pointer] in layout pixels; the
 * cursor shows while the mouse moves and hides after a few seconds or at a button press.
 */
object SdlInput : InputSource, KeyMap {
    private val ev = nativeHeap.allocArray<ByteVar>(64)
    override val released = ArrayList<Input.Button>()
    override val fromKeyboard = HashSet<Input.Button>()
    override val pointer = ArrayList<Pointer>()
    private val typedNow = StringBuilder()
    override val typed: String get() = typedNow.toString()
    override var textMode = false
    override var focused = true
    override val keys: KeyMap get() = this
    private var held: Input.Button? = null
    private var heldAt = 0.0
    private var repeatedAt = 0.0
    private val axes = IntArray(6)
    /** IMADEDIS_INPUT_LOG=1: every input event SDL reports goes to the log (finding phantom presses). */
    private val logInput = getenv("IMADEDIS_INPUT_LOG")?.toKString() == "1"

    private fun u32(o: Int) = (ev[o].toInt() and 0xff) or ((ev[o + 1].toInt() and 0xff) shl 8) or ((ev[o + 2].toInt() and 0xff) shl 16) or ((ev[o + 3].toInt() and 0xff) shl 24)
    private fun s16(o: Int) = ((ev[o].toInt() and 0xff) or (ev[o + 1].toInt() shl 8)).toShort().toInt()

    // ------------------------------------------------------------ keyboard keys
    private const val K_RIGHT = 0x4000004F; private const val K_LEFT = 0x40000050; private const val K_DOWN = 0x40000051; private const val K_UP = 0x40000052
    private const val K_KP_ENTER = 0x40000058
    override val buttons = listOf(Input.Button.UP, Input.Button.DOWN, Input.Button.LEFT, Input.Button.RIGHT, Input.Button.A, Input.Button.B,
        Input.Button.X, Input.Button.Y, Input.Button.L1, Input.Button.R1, Input.Button.L2, Input.Button.R2, Input.Button.SELECT, Input.Button.START, Input.Button.MENU)
    private val standard: Map<Input.Button, List<Int>> = mapOf(
        Input.Button.UP to listOf(K_UP), Input.Button.DOWN to listOf(K_DOWN), Input.Button.LEFT to listOf(K_LEFT), Input.Button.RIGHT to listOf(K_RIGHT),
        Input.Button.A to listOf(13, 32), Input.Button.B to listOf(27, 8), Input.Button.X to listOf('x'.code), Input.Button.Y to listOf('y'.code),
        Input.Button.L1 to listOf('q'.code), Input.Button.R1 to listOf('e'.code), Input.Button.L2 to listOf('1'.code), Input.Button.R2 to listOf('3'.code),
        Input.Button.SELECT to listOf('s'.code), Input.Button.START to listOf(9), Input.Button.MENU to listOf('m'.code),
    )
    private var keyMap: Map<Int, Input.Button> = invert(standard)
    private var bound: Map<Input.Button, List<Int>> = standard
    private fun invert(m: Map<Input.Button, List<Int>>) = HashMap<Int, Input.Button>().also { out -> for ((b, ks) in m) for (k in ks) out[k] = b }
    private fun name(code: Int) = Sdl.getKeyName(code)?.toKString()?.ifEmpty { null } ?: "#$code"
    private fun code(name: String): Int? = if (name.startsWith("#")) name.drop(1).toIntOrNull() else memScoped { Sdl.getKeyFromName(name.cstr.ptr).takeIf { it != 0 } }
    override fun current() = buttons.associateWith { b -> bound[b].orEmpty().map(::name) }
    override fun defaults() = buttons.associateWith { b -> standard[b].orEmpty().map(::name) }
    override fun use(map: Map<Input.Button, List<String>>) {
        bound = buttons.associateWith { b -> map[b]?.mapNotNull(::code) ?: standard[b].orEmpty() }
        keyMap = invert(bound)
    }
    private var capturing: ((String?) -> Unit)? = null
    override fun capture(done: (String?) -> Unit) { capturing = done }
    override fun cancelCapture() { capturing?.let { capturing = null; it(null) } }

    /**
     * The same press from two sources: the Deck in Desktop Mode also types keys for its buttons
     * (Steam's desktop layout / the controller's own keyboard mode) until gamepad mode takes over,
     * so each press arrived twice. A press is dropped when the other source pressed that button
     * within [TWIN_MS].
     */
    private val padAt = DoubleArray(Input.Button.entries.size) { -1e9 }
    private val keyAt = DoubleArray(Input.Button.entries.size) { -1e9 }
    private const val TWIN_MS = 250.0
    private fun twin(b: Input.Button, fromKey: Boolean): Boolean {
        val now = nowMs()
        val other = if (fromKey) padAt[b.ordinal] else keyAt[b.ordinal]
        (if (fromKey) keyAt else padAt)[b.ordinal] = now
        return now - other < TWIN_MS
    }

    private fun press(out: MutableList<Input.Button>, b: Input.Button, dir: Boolean) {
        out += b
        hideCursor()
        if (dir) { held = b; heldAt = nowMs(); repeatedAt = heldAt }
    }
    private fun release(b: Input.Button) { released += b; if (held == b) held = null }

    // ------------------------------------------------------------ mouse
    private var cursorShown = false
    private var wheelSum = 0f
    private var movedAt = 0.0
    private const val CURSOR_MS = 3000.0
    private fun hideCursor() { if (cursorShown) { cursorShown = false; Sdl.showCursor(0) } }
    /** Window coordinates -> layout pixels (the window may be scaled for high DPI). */
    private fun layout(x: Int, y: Int): Pair<Float, Float> = memScoped {
        val w = alloc<IntVar>(); val h = alloc<IntVar>()
        Sdl.getWindowSize(Sdl.window, w.ptr, h.ptr)
        val ww = maxOf(1, w.value); val wh = maxOf(1, h.value)
        x * Platform.layoutW.toFloat() / ww to y * Platform.layoutH.toFloat() / wh
    }
    private const val TOUCH_ID = -1 // SDL_TOUCH_MOUSEID: mouse events SDL makes from touches

    // ------------------------------------------------------------ remote testing
    private val fake = nativeHeap.allocArray<ByteVar>(64)
    private var polls = 0
    private val fakeText = StringBuilder()
    private fun put32(o: Int, v: Int) { for (i in 0 until 4) fake[o + i] = (v shr (8 * i)).toByte() }
    private fun push(type: Int, fill: () -> Unit) { for (i in 0 until 64) fake[i] = 0; put32(0, type); fill(); Sdl.pushEvent(fake) }
    /**
     * `/tmp/imadedis-sdl`: lines turned into real SDL events, so tests go through the same decoding as
     * a real keyboard and mouse: `key <name>` (down + up), `keydown <name>`, `keyup <name>`, `type <text>`,
     * `move x y`, `click x y [button]`, `down x y [button]`, `up x y [button]` (window coordinates;
     * 1 left, 2 middle, 3 right), `wheel n`.
     */
    private fun remote() {
        val f = File("/tmp/imadedis-sdl")
        if (!f.exists()) return
        val lines = try { f.readText().lines() } catch (_: Exception) { return }
        platform.posix.remove("/tmp/imadedis-sdl")
        for (l in lines) {
            val w = l.trim().split(" ").filter { it.isNotEmpty() }
            if (w.isEmpty()) continue
            fun keyEv(type: Int) { val c = code(w.drop(1).joinToString(" ")) ?: return; push(type) { fake[12] = if (type == 0x300) 1 else 0; put32(20, c) } }
            fun btn(type: Int) { val x = w[1].toInt(); val y = w[2].toInt(); val b = w.getOrNull(3)?.toInt() ?: 1
                push(type) { fake[16] = b.toByte(); fake[17] = if (type == 0x401) 1 else 0; fake[18] = 1; put32(20, x); put32(24, y) } }
            try {
                when (w[0]) {
                    "key" -> { keyEv(0x300); keyEv(0x301) }
                    "keydown" -> keyEv(0x300)
                    "keyup" -> keyEv(0x301)
                    // text goes straight in: a pushed TEXTINPUT crashes sdl2-compat (SDL3's text events hold a pointer)
                    "type" -> if (textMode) fakeText.append(l.trim().removePrefix("type").trim())
                    "move" -> push(0x400) { put32(20, w[1].toInt()); put32(24, w[2].toInt()) }
                    "click" -> { btn(0x401); btn(0x402) }
                    "down" -> btn(0x401)
                    "up" -> btn(0x402)
                    // y and preciseY (sdl2-compat, as on Fedora, rebuilds the event from the float)
                    "wheel" -> push(0x403) { put32(20, w[1].toInt()); put32(32, w[1].toFloat().toRawBits()) }
                }
            } catch (e: Exception) { Log.i("imadedis-sdl: $l: $e") }
        }
    }

    override fun poll(): List<Input.Button> {
        val out = ArrayList<Input.Button>()
        released.clear(); pointer.clear(); typedNow.clear(); fromKeyboard.clear()
        if (polls++ % 10 == 0) remote()
        typedNow.append(fakeText); fakeText.clear()
        while (Sdl.pollEvent(ev) != 0) {
            if (logInput) { val t = u32(0); if (t in 0x300..0x303 || t in 0x400..0x403 || t in 0x600..0x6FF || t in 0x650..0x655 || t == 0x200) Log.i("sdl event 0x${t.toString(16)} which=${u32(8)} b12=${ev[12].toInt() and 0xff} v16=${s16(16)} sym20=${u32(20)}") }
            when (u32(0)) {
                0x100 -> desktopExit(0) // SDL_QUIT: the window was closed
                0x200 -> when (ev[12].toInt() and 0xff) { // WINDOWEVENT: 12 FOCUS_GAINED, 13 FOCUS_LOST
                    12 -> { focused = true; Log.i("window: focus gained") }
                    13 -> { focused = false; Log.i("window: focus lost") }
                }
                0x653 -> { val which = u32(8); if (Sdl.isGameController(which) != 0) Sdl.controllerOpen(which).also { Log.i("controller $which") } }
                // SDL2: 0x650 CONTROLLERAXISMOTION, 0x651 BUTTONDOWN, 0x652 BUTTONUP, 0x653 DEVICEADDED
                0x651, 0x652 -> { // CONTROLLERBUTTON DOWN / UP
                    if (u32(0) == 0x651 && capturing != null) { cancelCapture(); continue }
                    val b = when (ev[12].toInt() and 0xff) {
                        0 -> Input.Button.A; 1 -> Input.Button.B; 2 -> Input.Button.X; 3 -> Input.Button.Y
                        4 -> Input.Button.SELECT; 6 -> Input.Button.START; 5 -> Input.Button.MENU
                        9 -> Input.Button.L1; 10 -> Input.Button.R1
                        11 -> Input.Button.UP; 12 -> Input.Button.DOWN; 13 -> Input.Button.LEFT; 14 -> Input.Button.RIGHT
                        else -> null
                    } ?: continue
                    val dir = b == Input.Button.UP || b == Input.Button.DOWN || b == Input.Button.LEFT || b == Input.Button.RIGHT
                    if (u32(0) == 0x651) { if (!twin(b, false)) press(out, b, dir) } else release(b)
                }
                0x650 -> { // CONTROLLERAXISMOTION: triggers as L2 / R2, the left stick as the d-pad (with a dead zone)
                    val axis = ev[12].toInt() and 0xff; val v = s16(16)
                    if (axis !in 0..5) continue
                    val old = axes[axis]
                    fun crossed(neg: Input.Button?, pos: Input.Button) {
                        val was = if (old > 16000) 1 else if (old < -16000) -1 else 0
                        val now = if (v > 16000) 1 else if (v < -16000) -1 else 0
                        if (was == now) return
                        if (was == 1) release(pos) else if (was == -1 && neg != null) release(neg)
                        if (now == 1) { if (!twin(pos, false)) press(out, pos, neg != null) } else if (now == -1 && neg != null) { if (!twin(neg, false)) press(out, neg, true) }
                    }
                    when (axis) {
                        0 -> crossed(Input.Button.LEFT, Input.Button.RIGHT)
                        1 -> crossed(Input.Button.UP, Input.Button.DOWN)
                        4 -> crossed(null, Input.Button.L2)
                        5 -> crossed(null, Input.Button.R2)
                    }
                    axes[axis] = v
                }
                0x300, 0x301 -> { // KEYDOWN / KEYUP (keysym.sym at 20; repeat at 13)
                    val down = u32(0) == 0x300
                    if (down && ev[13].toInt() != 0) continue // the key's own repeat: ours does it
                    val sym = u32(20)
                    if (down && capturing != null) { val c = capturing!!; capturing = null; c(name(sym)); continue }
                    // typing into the on-screen keyboard: only the arrows, Enter (done), Backspace (delete) and Esc (cancel) are buttons
                    val b = if (textMode) when (sym) {
                        K_RIGHT -> Input.Button.RIGHT; K_LEFT -> Input.Button.LEFT; K_DOWN -> Input.Button.DOWN; K_UP -> Input.Button.UP
                        13, K_KP_ENTER -> Input.Button.START; 8 -> Input.Button.B; 27 -> Input.Button.MENU
                        else -> null
                    } else keyMap[sym]
                    if (b == null) continue
                    val dir = b == Input.Button.UP || b == Input.Button.DOWN || b == Input.Button.LEFT || b == Input.Button.RIGHT
                    if (down) { if (!twin(b, true)) { press(out, b, dir); fromKeyboard += b } } else release(b)
                }
                0x303 -> if (textMode) { // TEXTINPUT: UTF-8 text at 12
                    val bytes = ArrayList<Byte>()
                    for (i in 12 until 44) { val c = ev[i]; if (c.toInt() == 0) break; bytes += c }
                    typedNow.append(bytes.toByteArray().decodeToString())
                }
                0x400 -> { // MOUSEMOTION: which 12, x 20, y 24
                    val touch = u32(12) == TOUCH_ID
                    if (!touch) { movedAt = nowMs(); if (!cursorShown) { cursorShown = true; Sdl.showCursor(1) } }
                    val (x, y) = layout(u32(20), u32(24))
                    pointer += Pointer(Pointer.Kind.MOVE, x, y, touch = touch)
                }
                0x401, 0x402 -> { // MOUSEBUTTON DOWN / UP: which 12, button 16, x 20, y 24
                    val touch = u32(12) == TOUCH_ID
                    val down = u32(0) == 0x401
                    val (x, y) = layout(u32(20), u32(24))
                    val kind = when (ev[16].toInt() and 0xff) {
                        1 -> if (down) Pointer.Kind.LEFT else Pointer.Kind.LEFT_UP
                        3 -> if (down) Pointer.Kind.RIGHT else Pointer.Kind.RIGHT_UP
                        2 -> if (down) Pointer.Kind.MIDDLE else null
                        4 -> if (down) Pointer.Kind.BACK else null
                        5 -> if (down) Pointer.Kind.FORWARD else null
                        else -> null
                    } ?: continue
                    pointer += Pointer(kind, x, y, touch = touch)
                }
                0x403 -> { // MOUSEWHEEL: y 20 (positive = away from the user), direction 24 (1 = flipped), preciseY 32 (float)
                    var dy = u32(20)
                    if (dy == 0) {
                        // smooth scrolling (trackpads, high-resolution wheels) moves in fractions: add them up to whole steps
                        wheelSum += Float.fromBits(u32(32))
                        dy = wheelSum.toInt(); wheelSum -= dy
                    } else wheelSum = 0f
                    if (u32(24) == 1) dy = -dy
                    if (dy != 0) pointer += Pointer(Pointer.Kind.WHEEL, 0f, 0f, wheel = dy)
                }
            }
        }
        if (cursorShown && nowMs() - movedAt > CURSOR_MS) hideCursor()
        held?.let { b ->
            val now = nowMs()
            if (now - heldAt >= 400 && now - repeatedAt >= 75) { out += b; repeatedAt = now }
        }
        return out
    }

    override fun close() {}
}

// ---------------------------------------------------------------- device duties: only what a desktop has
/** A command's output (through /bin/sh), or null if it failed to run. */
internal fun runOut(cmd: String): String? {
    val p = popen("$cmd 2>/dev/null", "r") ?: return null
    val sb = StringBuilder()
    memScoped {
        val buf = allocArray<ByteVar>(512)
        while (fgets(buf, 512, p) != null) sb.append(buf.toKString())
    }
    return if (pclose(p) == 0) sb.toString() else null
}

actual class Device actual constructor(private val card: File, private val data: IMadeDisData) {
    /**
     * Brightness is the system's on desktop (Steam / gamescope in Game Mode, KDE or GNOME on the
     * desktop, which override anything written behind their backs): 0 = no Brightness row and no
     * hold-Start gesture (decided 2026-12-10).
     */
    actual fun brightness(): Int = 0
    actual fun setBacklight(step: Int) {}
    actual fun lidOffMinutes(): Int = 3
    actual fun lidClosed(): Boolean = false
    /** A laptop's or the Deck's battery (BAT0 / BAT1 ...); null on a desktop. */
    actual fun battery(): Pair<Int, Boolean>? {
        val bat = File("/sys/class/power_supply").listFiles()?.firstOrNull { it.name.startsWith("BAT") } ?: return null
        val pc = File(bat, "capacity").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: return null
        return pc to (File(bat, "status").takeIf { it.isFile }?.readText()?.trim() == "Charging")
    }
    actual fun wifi(on: Boolean) {}
    actual fun ssh(on: Boolean) {}
    actual fun bootLogos(): Pair<ByteArray?, ByteArray?>? = null
    actual fun setBootLogo(bytes: ByteArray?): Boolean = false
    actual fun powerOff(sounds: Sounds?) {}
}

/**
 * The system's own volume (PipeWire's default output through wpctl, else PulseAudio's pactl), so
 * IMadeDis's row moves the same level as the Deck's buttons and the desktop's slider. IMadeDis's
 * own level is kept only where neither tool is there.
 */
actual class Volume actual constructor(private val data: IMadeDisData, card: File) {
    actual fun level(): Int {
        // "Volume: 0.46" or "Volume: 0.46 [MUTED]"
        runOut("wpctl get-volume @DEFAULT_AUDIO_SINK@")?.let { out ->
            if ("MUTED" in out) return 0
            Regex("Volume:\\s*([0-9.]+)").find(out)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return kotlin.math.round(it * 100).toInt().coerceIn(0, 100) }
        }
        runOut("pactl get-sink-volume @DEFAULT_SINK@")?.let { out -> Regex("(\\d+)%").find(out)?.groupValues?.get(1)?.toIntOrNull()?.let { return it.coerceIn(0, 100) } }
        return data.settings().optInt("volume", 70)
    }
    actual fun set(level: Int) {
        val v = level.coerceIn(0, 100)
        if (runOut("wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ $v% && wpctl set-mute @DEFAULT_AUDIO_SINK@ ${if (v == 0) 1 else 0}") != null) return
        if (runOut("pactl set-sink-volume @DEFAULT_SINK@ $v% && pactl set-sink-mute @DEFAULT_SINK@ ${if (v == 0) 1 else 0}") != null) return
        data.updateSettings { it.put("volume", v) }
    }
    actual fun step(dir: Int): Int { val v = ((level() + VOLUME_STEP / 2) / VOLUME_STEP * VOLUME_STEP + dir * VOLUME_STEP).coerceIn(0, 100); set(v); return v }
    /** IMadeDis's own clicks play at full level: the system volume already applies to them. */
    actual val soundsGain: Int get() = 100
}

/** The desktop's address (for IMadeDis Web); joining networks is the desktop's own job. */
actual object Wifi {
    actual class Network(actual val ssid: String, actual val signal: Int, actual val secured: Boolean)
    actual class Status(actual val ssid: String?, actual val ip: String?, actual val state: String?)
    actual fun status(): Status {
        val ip = run("hostname -I").trim().split(' ').firstOrNull { it.count { c -> c == '.' } == 3 }
        return Status(null, ip, if (ip != null) "COMPLETED" else null)
    }
    actual fun scan(): List<Network> = emptyList()
    actual fun known(): Map<String, Int> = emptyMap()
    actual fun join(ssid: String, password: String?): Boolean = false
    private fun run(cmd: String): String {
        val f = popen("$cmd 2>/dev/null", "r") ?: return ""
        val sb = StringBuilder()
        memScoped { val buf = allocArray<ByteVar>(1024); while (fgets(buf, 1024, f) != null) sb.append(buf.toKString()) }
        pclose(f)
        return sb.toString()
    }
}

/**
 * Starting games on desktop: the system's ES-DE command for Linux (ES-DE's own table bundled,
 * ES-DE's custom_systems first - EmuDeck writes its launchers there) with ES-DE's find rules,
 * run with /bin/sh beside IMadeDis, which waits (the main loop polls [poll]). The command's output
 * goes to ~/.cache/imadedis/last-game.log. Sessions go into playlog.jsonl and play_log.txt as on
 * the other builds.
 */
actual class RetroArch actual constructor(private val card: File, private val data: IMadeDisData, private val shelf: ShelfStore) {
    private var library: Library? = null
    private var tables: EsdeTables = EsdeTables.NONE
    private var esde: Esde? = null
    private val home = env("HOME") ?: "/"
    private val path get() = (env("PATH") ?: "/usr/local/bin:/usr/bin:/bin").split(':').filter { it.isNotEmpty() }
    private val gameLog get() = File(Platform.cache, "last-game.log")

    actual fun attach(library: Library, tables: EsdeTables, esde: Esde) { this.library = library; this.tables = tables; this.esde = esde }
    actual val choiceField = "altemulator"

    /** Read each time (cheap): the user may install an emulator or edit the custom rules while IMadeDis runs. */
    private fun rules() = UnixFindRules.parse(esde?.customFindRulesFile?.takeIf { it.isFile }?.let { try { it.readText() } catch (_: Exception) { null } }, tables.findRulesXml)

    private fun summary(system: String) = library?.systems()?.firstOrNull { it.def.name == system }

    actual fun cores(system: String): List<String> {
        val sum = summary(system) ?: return emptyList()
        val r = rules()
        val first = Launch.chooseCommand(sum.def, sum.alternativeEmulator, null)
        val labelled = sum.def.commands.filter { !it.label.isNullOrBlank() }.distinctBy { it.label }
        val ok = labelled.filter { it.label == first?.label || UnixLaunch.available(it, r, home, path) }
        return (ok.filter { it.label == first?.label } + ok.filter { it.label != first?.label }).map { it.label!! }
    }

    private var pid = 0
    private var rec: JSONObject? = null
    actual val running get() = pid > 0 || backgroundDone != null

    actual fun launch(g: Game, release: () -> Unit): String? {
        val sum = summary(g.system) ?: return tr("err.no_find_rule", "emulator" to g.system)
        val cmd = Launch.chooseCommand(sum.def, sum.alternativeEmulator, g.meta["altemulator"])
            ?: return tr("err.the_launch_command_names_no_emulator")
        val plan = try { UnixLaunch.plan(cmd, g.file, sum.def.romDir, g.system, g.name, rules(), home, path) }
            catch (e: LaunchError) { return e.message }
        plan.startDir?.let { File(it).mkdirs() }
        val log = gameLog
        val shell = buildString {
            // the emulator gets the system's environment, not the AppImage's (an emulator that is itself an AppImage reads these)
            append("unset APPDIR APPIMAGE ARGV0 OWD IMADEDIS_ASSETS IMADEDIS_LIB; ")
            append("{ ")
            plan.startDir?.let { append("cd ").append(UnixLaunch.escape(it)).append(" && ") }
            append(plan.shell).append("\n} > ").append(UnixLaunch.escape(log.path)).append(" 2>&1")
        }
        try { log.writeText("") } catch (_: Exception) {}
        Log.i("starting ${g.name} with ${plan.label ?: "?"}: ${plan.shell}" + (plan.startDir?.let { " (in $it)" } ?: ""))
        val child = spawnShell(shell)
        if (child <= 0) return tr("err.emulator_exit", "code" to "spawn", "log" to strerror(errno)?.toKString().orEmpty())
        if (plan.background) { // not waited for and not a session: IMadeDis comes straight back
            Log.i("running in the background")
            backgroundDone = JSONObject().put("system", g.system).put("id", g.id).put("name", g.name)
            return null
        }
        pid = child
        rec = JSONObject().put("system", g.system).put("id", g.id).put("name", g.name).put("emulator", plan.label ?: "").put("start", nowEpochMs())
        return null
    }

    private var backgroundDone: JSONObject? = null

    actual fun poll(): JSONObject? {
        backgroundDone?.let { backgroundDone = null; return it }
        if (pid <= 0) return null
        val (done, status) = memScoped {
            val st = alloc<IntVar>()
            val r = waitpid(pid, st.ptr, WNOHANG)
            (r == pid || r < 0) to st.value
        }
        if (!done) return null
        pid = 0
        val r = rec ?: return null
        rec = null
        val end = nowEpochMs()
        r.put("end", end)
        val secs = (end - r.optLong("start", end)) / 1000
        val code = if (status and 0x7f == 0) (status shr 8) and 0xff else 128 + (status and 0x7f)
        Log.i("back from ${r.optString("name")} after ${secs}s, exit code $code")
        if (code != 0 && secs < 10) {
            // it did not really start: say why (the end of its output) and record nothing
            val tail = try { gameLog.readText().trim().lines().lastOrNull { it.isNotBlank() }.orEmpty().take(200) } catch (_: Exception) { "" }
            r.put("error", tr("err.emulator_exit", "code" to code.toString(), "log" to tail.ifEmpty { gameLog.path }))
            return r
        }
        try { shelf.update { it.addPlay(r.getString("system"), r.getString("id"), secs, end / 1000); true } } catch (_: Exception) {}
        try { File(data.root, "playlog.jsonl").appendText(r.toString() + "\n") } catch (_: Exception) {}
        return r
    }

    actual fun returned(): JSONObject? = null

    /** posix_spawn and environ are not in Kotlin/Native's posix bindings: from libc itself. */
    private object libc {
        val lib = Lib("libc.so.6")
        val posixSpawn = lib.fn<(CPointer<pid_tVar>?, CPointer<ByteVar>?, COpaquePointer?, COpaquePointer?, CPointer<CPointerVar<ByteVar>>?, CPointer<CPointerVar<ByteVar>>?) -> Int>("posix_spawn")
        val environ: CPointer<CPointerVar<CPointerVar<ByteVar>>> = lib.sym("environ").reinterpret()
    }

    private fun nowEpochMs(): Long = memScoped { val tv = alloc<timeval>(); gettimeofday(tv.ptr, null); tv.tv_sec * 1000 + tv.tv_usec / 1000 }

    /** /bin/sh -c <command>, with IMadeDis's environment (posix_spawn: no fork of the Kotlin runtime). */
    private fun spawnShell(command: String): Int = memScoped {
        val pidVar = alloc<pid_tVar>()
        val argv = allocArrayOf("sh".cstr.ptr, "-c".cstr.ptr, command.cstr.ptr, null)
        val r = libc.posixSpawn(pidVar.ptr, "/bin/sh".cstr.ptr, null, null, argv, libc.environ.pointed.value)
        if (r != 0) { set_posix_errno(r); -1 } else pidVar.value
    }
}
