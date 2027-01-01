package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import kotlinx.cinterop.*
import platform.posix.*
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker

/**
 * IMadeDis's cart sounds (insert, eject, wrap tear: 48 kHz mono 16-bit PCM in assets/sfx) through
 * ALSA (BaseOS's libasound.so.2, found with dlopen) on "default". A small mixer on its own worker:
 * the device stays open while sounds play (and a little after), sounds that overlap are mixed (an
 * insert click no longer waits for the tear's sound to end), 10 ms blocks with about 30 ms in
 * ALSA's buffer. Opening the device takes about 250 ms on the RG SP, so it is held open (silence)
 * while the shelf is showing ([hold]); [stop] closes it before RetroArch gets the screen and the
 * sound. Clips are read at start-up. Scaled by the volume
 * (gain = level², Fragile's curve). Off when the "sounds" setting is false.
 */
@OptIn(ObsoleteWorkersApi::class)
class Sounds(private val dir: File, private val level: () -> Int, private val enabled: () -> Boolean, private val legacy: Boolean = false) {
    /** `clickMs`: where the click is in IMadeDis's clip (make_sounds.py); `legacyClickMs`: in Fragile's. */
    enum class Sfx(val file: String, val gain: Float, val clickMs: Int, val legacyClickMs: Int) {
        INSERT("insert", 1.0f, 88, 97), EJECT("eject", 1.0f, 18, 21), WRAP_TEAR("wrap_tear", 0.8f, 0, 0)
    }

    /** Where the click is in the clip of the set in use. */
    fun clickMs(s: Sfx) = if (legacy) s.legacyClickMs else s.clickMs

    private val lib: COpaquePointer? by lazy { dlopen("libasound.so.2", RTLD_NOW) }
    private fun <F : Function<*>> fn(name: String): CPointer<CFunction<F>>? = lib?.let { dlsym(it, name)?.reinterpret() }
    private val open by lazy { fn<(CPointer<COpaquePointerVar>?, CPointer<ByteVar>?, Int, Int) -> Int>("snd_pcm_open") }
    private val setParams by lazy { fn<(COpaquePointer?, Int, Int, UInt, UInt, Int, UInt) -> Int>("snd_pcm_set_params") }
    private val writei by lazy { fn<(COpaquePointer?, COpaquePointer?, ULong) -> Long>("snd_pcm_writei") }
    private val drain by lazy { fn<(COpaquePointer?) -> Int>("snd_pcm_drain") }
    private val close by lazy { fn<(COpaquePointer?) -> Int>("snd_pcm_close") }
    private val recover by lazy { fn<(COpaquePointer?, Int, Int) -> Int>("snd_pcm_recover") }
    private val delay by lazy { fn<(COpaquePointer?, CPointer<LongVar>?) -> Int>("snd_pcm_delay") }

    private class Voice(val pcm: ShortArray, val gain: Float, var pos: Int = 0)

    /**
     * Sound that arrives as it is made (a screensaver video's): 48 kHz mono blocks pushed by the
     * decoder, mixed with the clips until [close]. [queuedMs] lets the decoder keep a little ahead.
     */
    inner class Stream internal constructor() {
        private val parts = ArrayDeque<ShortArray>()
        private var pos = 0
        internal var queued = 0
        @kotlin.concurrent.Volatile var closed = false; private set
        fun push(pcm: ShortArray) {
            if (pcm.isEmpty() || closed) return
            lock.withLock {
                parts.addLast(pcm); queued += pcm.size
                // nobody playing it (no sound device): keep at most a second, the newest
                while (queued > 48_000 && parts.size > 1) { val p = parts.removeFirst(); queued -= p.size - pos; pos = 0 }
            }
            startMixer()
        }
        val queuedMs: Double get() = lock.withLock { queued } / 48.0
        /** A sound device is open and taking samples (else waiting for room would wait forever). */
        val live: Boolean get() = deviceOpen
        fun close() { lock.withLock { closed = true; parts.clear(); queued = 0; streams.remove(this) } }
        /** Adds up to acc.size samples into acc (called by the mixer, under the lock). */
        internal fun mixInto(acc: IntArray) {
            var i = 0
            while (i < acc.size) {
                val p = parts.firstOrNull() ?: break
                val n = minOf(acc.size - i, p.size - pos)
                for (k in 0 until n) acc[i + k] += p[pos + k].toInt()
                i += n; pos += n; queued -= n
                if (pos >= p.size) { parts.removeFirst(); pos = 0 }
            }
        }
    }
    private val streams = ArrayList<Stream>()
    @kotlin.concurrent.Volatile private var deviceOpen = false
    /** When opening the device last failed: no new try for a few seconds (and no log line per sound). */
    @kotlin.concurrent.Volatile private var failedAt = -1e9 // < 0: the last open worked
    /** A new stream (not affected by the Sounds switch: the screensaver has its own Sound setting). */
    fun stream(): Stream = Stream().also { s -> lock.withLock { streams += s; closing = false; openUntil = maxOf(openUntil, nowMs() + IDLE_MS) }; startMixer() }

    private val clips = HashMap<Sfx, ShortArray>()
    private val lock = Lock()
    private val pending = ArrayList<Voice>()
    /** The mixer is running (the device open); main thread and worker, under [lock]. */
    private var mixing = false
    /** Keep the device open until then (ms), even with nothing to play. */
    private var openUntil = 0.0
    /** Keep it open with nothing to play ([hold]). */
    private var holding = false
    /** Close now, whatever is playing ([stop]). */
    private var closing = false
    private val worker = Worker.start(name = "sounds")

    init { worker.executeAfter(0L) { for (s in Sfx.values()) clip(s) } }

    private fun clip(s: Sfx): ShortArray? = lock.withLock {
        clips[s] ?: File(dir, "${s.file}.pcm").takeIf { it.isFile }?.readBytes()?.let { b ->
            ShortArray(b.size / 2) { i -> ((b[i * 2 + 1].toInt() shl 8) or (b[i * 2].toInt() and 0xff)).toShort() }
        }?.also { clips[s] = it }
    }

    /** From play() to the sound at the speaker while the device is open: one block plus ALSA's buffer (measured). */
    @kotlin.concurrent.Volatile var latencyMs = 40.0
        private set

    fun play(s: Sfx) {
        if (!enabled()) return
        val g = (level() / 100f).let { it * it } * s.gain
        if (g <= 0f) return
        val pcm = clip(s) ?: return
        lock.withLock { pending += Voice(pcm, g); openUntil = maxOf(openUntil, nowMs() + IDLE_MS); closing = false }
        startMixer()
    }

    /** Play ready-made samples (48 kHz mono, already at their volume), e.g. the power-off chime. */
    fun playPcm(pcm: ShortArray) {
        lock.withLock { pending += Voice(pcm, 1f); openUntil = maxOf(openUntil, nowMs() + IDLE_MS); closing = false }
        startMixer()
    }

    /** A sound is coming soon: open the device now (silence) so it starts on time. */
    fun wake(forMs: Double = 1500.0) {
        if (!enabled()) return
        lock.withLock { openUntil = maxOf(openUntil, nowMs() + forMs) }
        startMixer()
    }

    /** Hold the device open (the shelf is showing) or let it close when idle (screen off). */
    fun hold(on: Boolean) {
        if (on && !enabled()) return
        lock.withLock { holding = on; if (on) closing = false }
        if (on) startMixer()
    }

    /** Close the device and wait (at most half a second) until it is closed: before a game starts. */
    fun stop() {
        lock.withLock { holding = false; closing = true; pending.clear(); openUntil = 0.0 }
        val until = nowMs() + 500
        while (lock.withLock { mixing } && nowMs() < until) usleep(5_000u)
    }

    private fun startMixer() {
        if (nowMs() - failedAt < 5000) return
        val start = lock.withLock { if (mixing) false else { mixing = true; true } }
        if (start) worker.executeAfter(0L) { try { mix() } catch (e: Throwable) { Log.i("sounds: $e") } finally { lock.withLock { mixing = false } } }
    }

    private fun mix() {
        val o = open ?: return; val sp = setParams ?: return; val w = writei ?: return
        memScoped {
            val h = alloc<COpaquePointerVar>()
            val t0 = nowMs()
            val rc = o(h.ptr, "default".cstr.ptr, 0, 0)
            if (rc != 0) { if (failedAt < 0) Log.i("sounds: can't open the sound device (ALSA $rc); trying again every 5 s"); failedAt = nowMs(); lock.withLock { pending.clear() }; return }
            val pcmH = h.value
            try {
                // S16_LE (2), RW interleaved (3), mono, 48 kHz, resample allowed, 30 ms
                val prc = sp(pcmH, 2, 3, 1u, 48000u, 1, 30_000u)
                if (prc != 0) { failedAt = nowMs(); Log.i("sounds: the sound device refused 48 kHz mono (ALSA $prc)"); lock.withLock { pending.clear() }; return }
                deviceOpen = true; failedAt = -1e9
                Log.i("sounds: device open in ${(nowMs() - t0).toInt()} ms")
                val voices = ArrayList<Voice>()
                val block = ShortArray(BLOCK)
                val acc = IntArray(BLOCK)
                var measured = false
                while (true) {
                    val stop = lock.withLock {
                        voices += pending; pending.clear()
                        if (closing || (voices.isEmpty() && streams.isEmpty() && !holding && nowMs() > openUntil)) { mixing = false; true } else false
                    }
                    if (stop) break
                    acc.fill(0)
                    val it = voices.iterator()
                    while (it.hasNext()) {
                        val v = it.next()
                        val n = minOf(BLOCK, v.pcm.size - v.pos)
                        for (i in 0 until n) acc[i] += (v.pcm[v.pos + i] * v.gain).toInt()
                        v.pos += n
                        if (v.pos >= v.pcm.size) it.remove()
                    }
                    lock.withLock { for (s in streams) s.mixInto(acc) }
                    for (i in 0 until BLOCK) block[i] = acc[i].coerceIn(-32768, 32767).toShort()
                    var off = 0
                    block.usePinned { p ->
                        while (off < BLOCK) {
                            val n = w(pcmH, p.addressOf(off), (BLOCK - off).toULong())
                            if (n < 0) { if (recover?.invoke(pcmH, n.toInt(), 1) != 0) return else continue }
                            off += n.toInt()
                        }
                    }
                    if (!measured && voices.isNotEmpty()) {
                        measured = true
                        val q = alloc<LongVar>()
                        if (delay?.invoke(pcmH, q.ptr) == 0) {
                            latencyMs = q.value / 48.0
                            Log.i("sounds: ${latencyMs.toInt()} ms queued ahead of the speaker")
                        }
                    }
                }
                if (!lock.withLock { closing }) drain?.invoke(pcmH)
            } finally { deviceOpen = false; close?.invoke(pcmH) }
        }
    }

    companion object {
        /** 10 ms at 48 kHz. */
        private const val BLOCK = 480
        /** The device stays open this long after the last sound. */
        private const val IDLE_MS = 1500.0
    }
}
