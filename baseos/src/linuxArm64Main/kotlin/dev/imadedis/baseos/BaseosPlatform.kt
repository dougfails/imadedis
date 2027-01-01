package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import kotlinx.cinterop.*
import platform.posix.exit
import platform.posix.sleep

/**
 * IMadeDis for BaseOS (Anbernic H700 handhelds; first the RG SP). BaseOS starts it as
 * System/frontend from the card root (/mnt/sdcard). Reads the card's library with the shared code
 * (ES-DE's layout, or Slot / Fragile's Games/ and Labels/, or NextUI's Roms/), and shows the
 * systems shelf and games shelves in IMadeDis's look.
 *
 * Testing over SSH: `echo N > /tmp/imadedis-goto` selects item N on the current shelf, and
 * `echo a > /tmp/imadedis-key` (a, b, l1, r1, up, down, left, right) presses a button.
 */
fun main(args: Array<String>) {
    if (args.size >= 2 && args[0] == "--watch-quit") { watchQuit(args[1].toIntOrNull() ?: return, args.getOrNull(2)?.toIntOrNull() ?: 1000, args.getOrNull(3) == "resume"); return }
    // the lid stayed closed through a game, which saved and quit: record it and power off, without lighting the screen
    val card = File("/mnt/sdcard")
    if (File(card, "IMadeDis/.poweroff").isFile) {
        val data = IMadeDisData(card)
        File(card, "IMadeDis/.poweroff").delete()
        RetroArch(card, data, ShelfStore(data)).returned()
        Device(card, data).powerOff()
        sleep(60u); return
    }
    runApp()
}

actual object Platform {
    actual val name = "BaseOS"
    actual val layoutW = 720
    actual val layoutH = 480
    actual val assets = "System/imadedis/assets"
    actual val cache = File("System/imadedis/cache")
    actual val secrets = File("/data")
    actual val logPath = "imadedis.log"
    private val card = File("/mnt/sdcard").takeIf { it.isDirectory } ?: File(".")
    actual val dataBase get() = card
    actual val esdeBase get() = card
    actual val storage get() = card
    actual val gamesCandidates get() = listOf("ROMs", "Roms", "roms", "Games").map { File(card, it) }
    actual fun openScreen(): Screen = MaliScreen(layoutW, layoutH)
    actual fun openInput(): InputSource = EvdevInput()
    /** BaseOS starts the front end again when it exits: don't spin. */
    actual fun failed() { sleep(30u); exit(1) }
    actual fun exitApp() { exit(0) }
    /** BaseOS starts the front end again when it exits. */
    actual fun restart() { exit(0) }
    actual fun reportFacts(): List<Pair<String, String>> = listOfNotNull(
        "Platform" to "BaseOS",
        "Device" to (readSmall("/proc/device-tree/model") ?: "Anbernic RG SP"),
        readSmall("/proc/sys/kernel/osrelease")?.let { "Kernel" to it },
        osPrettyName()?.let { "Userland" to it },
        "Free memory" to ((readSmall("/proc/meminfo")?.lineSequence()?.firstOrNull { it.startsWith("MemAvailable:") }?.substringAfter(':')?.trim()) ?: "-"),
    )

    actual val updateSuffix = "-RG-SP-BaseOS.zip"
    actual fun updateDir(): File? = File(card, "IMadeDis/updates")
    /** The release zip's System/ folder over the card's (each file written beside its old self and renamed over it). */
    actual fun installUpdate(file: File): String? = try {
        val n = dev.imadedis.io.Zip.extract(file, card, "System/") { f, mode -> platform.posix.chmod(f.path, mode.convert()) }
        Log.i("update: $n files from ${file.name}")
        file.delete()
        null
    } catch (e: Exception) { Log.i("update failed: ${e.message}"); e.message ?: "?" }
    actual fun restartUpdated() { exit(0) }
}

/**
 * EGL + GLES2 on the vendor Mali blob with its fbdev window system: the native window is a
 * `struct fbdev_window { unsigned short width, height; }`, and eglSwapBuffers shows the frame on
 * /dev/fb0. Looked up with dlopen/dlsym, nothing linked at build time.
 */
class MaliScreen(override val pixelW: Int, override val pixelH: Int) : Screen {
    private val egl = Lib("libEGL.so.1")
    private val eglGetDisplay = egl.fn<(COpaquePointer?) -> COpaquePointer?>("eglGetDisplay")
    private val eglInitialize = egl.fn<(COpaquePointer?, CPointer<IntVar>?, CPointer<IntVar>?) -> UInt>("eglInitialize")
    private val eglChooseConfig = egl.fn<(COpaquePointer?, CPointer<IntVar>?, CPointer<COpaquePointerVar>?, Int, CPointer<IntVar>?) -> UInt>("eglChooseConfig")
    private val eglBindAPI = egl.fn<(UInt) -> UInt>("eglBindAPI")
    private val eglCreateWindowSurface = egl.fn<(COpaquePointer?, COpaquePointer?, COpaquePointer?, CPointer<IntVar>?) -> COpaquePointer?>("eglCreateWindowSurface")
    private val eglCreateContext = egl.fn<(COpaquePointer?, COpaquePointer?, COpaquePointer?, CPointer<IntVar>?) -> COpaquePointer?>("eglCreateContext")
    private val eglMakeCurrent = egl.fn<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> UInt>("eglMakeCurrent")
    private val eglSwapBuffers = egl.fn<(COpaquePointer?, COpaquePointer?) -> UInt>("eglSwapBuffers")
    private val eglSwapInterval = egl.fn<(COpaquePointer?, Int) -> UInt>("eglSwapInterval")
    private val eglGetError = egl.fn<() -> Int>("eglGetError")
    private val eglDestroySurface = egl.fn<(COpaquePointer?, COpaquePointer?) -> UInt>("eglDestroySurface")
    private val eglDestroyContext = egl.fn<(COpaquePointer?, COpaquePointer?) -> UInt>("eglDestroyContext")
    private val eglTerminate = egl.fn<(COpaquePointer?) -> UInt>("eglTerminate")
    private var dpy: COpaquePointer? = null
    private var surface: COpaquePointer? = null
    private var context: COpaquePointer? = null

    private fun MemScope.ints(vararg v: Int): CPointer<IntVar> = allocArray<IntVar>(v.size).also { for (i in v.indices) it[i] = v[i] }

    init {
        dpy = eglGetDisplay(null) ?: error("no EGL display")
        memScoped {
            val maj = alloc<IntVar>(); val min = alloc<IntVar>()
            check(eglInitialize(dpy, maj.ptr, min.ptr) != 0u) { "eglInitialize: 0x${eglGetError().toString(16)}" }
            Log.i("EGL ${maj.value}.${min.value}")
            eglBindAPI(0x30A0u) // EGL_OPENGL_ES_API
            val attrs = ints(0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, // RGBA 8888
                0x3033, 0x0004, 0x3040, 0x0004, 0x3038)                          // window, ES2, end
            val cfg = alloc<COpaquePointerVar>(); val n = alloc<IntVar>()
            check(eglChooseConfig(dpy, attrs, cfg.ptr, 1, n.ptr) != 0u && n.value > 0) { "no EGL config: 0x${eglGetError().toString(16)}" }
            // struct fbdev_window: two unsigned shorts, kept for the life of the surface
            val win = nativeHeap.allocArray<UShortVar>(2).also { it[0] = pixelW.toUShort(); it[1] = pixelH.toUShort() }
            surface = eglCreateWindowSurface(dpy, cfg.value, win, null) ?: error("eglCreateWindowSurface: 0x${eglGetError().toString(16)}")
            val ctxAttrs = ints(0x3098, 2, 0x3038) // EGL_CONTEXT_CLIENT_VERSION 2
            val ctx = eglCreateContext(dpy, cfg.value, null, ctxAttrs) ?: error("eglCreateContext: 0x${eglGetError().toString(16)}")
            context = ctx
            check(eglMakeCurrent(dpy, surface, surface, ctx) != 0u) { "eglMakeCurrent: 0x${eglGetError().toString(16)}" }
            eglSwapInterval(dpy, 1)
        }
    }

    override fun swap() { eglSwapBuffers(dpy, surface) }

    override fun release() {
        eglMakeCurrent(dpy, null, null, null)
        surface?.let { eglDestroySurface(dpy, it) }
        context?.let { eglDestroyContext(dpy, it) }
        eglTerminate(dpy)
        surface = null; context = null
    }
}
