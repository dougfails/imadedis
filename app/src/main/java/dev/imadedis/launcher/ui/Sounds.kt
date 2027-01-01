package dev.imadedis.launcher.ui

import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.imadedis.Log
import java.util.concurrent.Executors

/**
 * Fragile's cart sounds (crates/slot/src/audio/sfx.rs): 48 kHz mono PCM clips at Fragile's
 * levels. Insert has a short lead before its click, so callers time it to the cart seating.
 */
class Sounds(private val assets: AssetManager, private val enabled: () -> Boolean) {
    /** `leadS`: where the click is in the clip, for Fragile's clips (`legacyLeadS`) and IMadeDis's (make_sounds.py). */
    enum class Sfx(val file: String, val level: Float, private val ownLeadS: Float, private val legacyLeadS: Float) {
        INSERT("insert", 1.0f, 0.088f, 0.097f),
        EJECT("eject", 1.0f, 0.018f, 0.021f),
        WRAP_TEAR("wrap_tear", 0.8f, 0f, 0f);

        val leadS get() = if (dev.imadedis.art.ArtSet.legacy) legacyLeadS else ownLeadS
    }

    /**
     * How long after play() a sound is actually heard (the output path's latency), measured from
     * the track's own timestamps the first few times a sound plays. Callers start sounds this much
     * early so a click lands on the picture. A guess until measured.
     */
    @Volatile var latencyMs = 25L
        private set
    private val measured = ArrayList<Long>()

    /** Milliseconds from play() to the sound's click being heard. */
    fun heardAfterMs(s: Sfx): Long = latencyMs + (s.leadS * 1000).toLong()

    private val tracks = HashMap<Sfx, AudioTrack>()
    private val pool = Executors.newSingleThreadExecutor()

    init { pool.execute { Sfx.values().forEach { load(it)?.let { t -> warm(t) } } } }

    /**
     * Play each clip once, silently, when loading: a track's first start is slow (139 ms against
     * 19 ms afterwards, measured on the Retroid), which would make the first insert click late.
     * The warm-up's timestamps also give the first latency measurements.
     */
    private fun warm(t: AudioTrack) = try {
        t.setVolume(0f)
        val asked = System.nanoTime()
        t.play()
        measure(t, asked, record = false)
        t.stop(); t.reloadStaticData()
        t.setVolume(1f)
    } catch (e: Exception) { Log.w("IMadeDisSfx", "warm: $e") }

    private fun load(s: Sfx): AudioTrack? = synchronized(tracks) {
        tracks[s]?.let { return it }
        try {
            val bytes = assets.open(dev.imadedis.art.ArtSet.path("sfx/${s.file}.pcm")).use { it.readBytes() }
            val pcm = ShortArray(bytes.size / 2) { i ->
                val v = ((bytes[i * 2 + 1].toInt() shl 8) or (bytes[i * 2].toInt() and 0xff)).toShort()
                (v * s.level).toInt().coerceIn(-32768, 32767).toShort()
            }
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            t.write(pcm, 0, pcm.size)
            tracks[s] = t
            t
        } catch (e: Exception) { Log.w("IMadeDisSfx", "load ${s.file}: $e"); null }
    }

    fun on() = enabled()

    fun play(s: Sfx) {
        if (!enabled()) return
        pool.execute {
            val t = load(s) ?: return@execute
            try {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
                t.reloadStaticData()
                val asked = System.nanoTime()
                t.play()
                if (measured.size < 5) measure(t, asked)
            } catch (e: Exception) { Log.w("IMadeDisSfx", "play ${s.file}: $e") }
        }
    }

    /** The track's timestamp says which frame was heard when: back-date frame 0 and compare with play(). */
    private fun measure(t: AudioTrack, asked: Long, record: Boolean = true) {
        val ts = android.media.AudioTimestamp()
        val until = asked + 400_000_000L
        while (System.nanoTime() < until) {
            if (t.getTimestamp(ts) && ts.framePosition > 0) {
                val startNs = ts.nanoTime - ts.framePosition * 1_000_000_000L / 48_000
                val ms = (startNs - asked) / 1_000_000
                if (!record) { Log.i("IMadeDisSfx", "warm-up start ${ms} ms"); return }
                if (ms in 0..400) {
                    measured += ms
                    latencyMs = measured.sorted()[measured.size / 2]
                    Log.i("IMadeDisSfx", "output latency ${ms} ms (using $latencyMs)")
                }
                return
            }
            Thread.sleep(5)
        }
    }

    fun release() { pool.execute { synchronized(tracks) { tracks.values.forEach { it.release() }; tracks.clear() } } }
}
