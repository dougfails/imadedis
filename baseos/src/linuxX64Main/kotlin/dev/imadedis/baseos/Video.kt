package dev.imadedis.baseos

import dev.imadedis.io.Lock
import dev.imadedis.io.startThread
import ffmpeg.*
import cnames.structs.SwrContext
import kotlinx.cinterop.*

/**
 * Screensaver videos with FFmpeg (our slim LGPL build in the AppImage: desktop/ffmpeg). One thread
 * per video reads the file, decodes, scales pictures to RGBA at the size they are shown (swscale)
 * and keeps up to [AHEAD] of them ready; sound is made 48 kHz mono (swresample) and pushed into
 * IMadeDis's mixer a little ahead. Pictures fall due by the wall clock from the first one shown.
 */
actual class VideoPlayer actual constructor() {
    actual val available = true

    /** The video playing now: each has its own decoder thread, queue and stop flag, so one ending never mixes into the next. */
    private var cur: Session? = null

    actual val ended: Boolean get() = cur?.ended ?: true

    actual fun open(path: String, maxW: Int, maxH: Int, sound: Sounds?): Boolean {
        cur?.close(); cur = null
        if (!dev.imadedis.io.File(path).isFile) return false
        cur = Session().also { it.stream = sound?.stream(); it.start(path, maxW, maxH) }
        return true
    }
    actual fun frame(aheadMs: Double): VideoFrame? = cur?.frame(aheadMs)
    actual fun recycle(f: VideoFrame) { cur?.recycle(f) }
    actual fun close() { cur?.close(); cur = null }

    private class Session {
        private val lock = Lock()
        private val queue = ArrayDeque<Pair<Double, VideoFrame>>()
        @kotlin.concurrent.Volatile var stop = false
        @kotlin.concurrent.Volatile private var done = false
        var stream: Sounds.Stream? = null
        private var clockStart = -1.0
        private var firstPts = 0.0
        /** For the log: pictures shown, and pictures that were already late (skipped for a newer one). */
        private var shown = 0
        private var skipped = 0
        private var name = ""

            val ended: Boolean get() = done && lock.withLock2 { queue.isEmpty() }

            fun start(path: String, maxW: Int, maxH: Int) {
                name = path.substringAfterLast('/')
                val s = stream
                startThread("video") {
                    try { decode(path, maxW, maxH, s) } catch (e: Throwable) { Log.i("video: $path: $e") }
                    finally { done = true }
                }
            }

        fun frame(aheadMs: Double): VideoFrame? = lock.withLock2 {
            val head = queue.firstOrNull() ?: return@withLock2 null
            if (clockStart < 0) { clockStart = nowMs(); firstPts = head.first; queue.removeFirst(); shown++; return@withLock2 head.second }
            val clock = firstPts + (nowMs() + aheadMs - clockStart) / 1000.0
            if (head.first > clock) return@withLock2 null
            // ES-DE's rule (VideoFFmpegComponent::outputFrames): every picture is shown at least once, one per refresh;
            // a picture is passed over only when the next one is already three picture-times late (the machine can't keep
            // up). Taking the newest due picture instead skipped one and held another whenever a picture's time sat near a
            // refresh - a 60 fps video on a 60 Hz screen drifts through that point again and again: an uneven judder.
            var due = queue.removeFirst()
            while (queue.isNotEmpty()) {
                val next = queue.first()
                val dur = (next.first - due.first).takeIf { it > 0.0 && it < 0.5 } ?: lastDur
                lastDur = dur
                if (clock - next.first < 3 * dur) break
                skipped++; recycleLocked(due.second); due = queue.removeFirst()
            }
            shown++
            due.second
        }
        /** The last gap between two pictures' times (seconds). */
        private var lastDur = 1.0 / 30

        /** Buffers of shown pictures, filled again by the decoder (no 1 MB allocation per picture). */
        private val spare = ArrayList<ByteArray>()
        fun recycle(f: VideoFrame) { lock.withLock2 { recycleLocked(f) } }
        private fun recycleLocked(f: VideoFrame) { if (spare.size < AHEAD + 2) spare += f.rgba }

        fun close() {
            if (shown > 0) Log.i("video: $name: $shown pictures shown, $skipped skipped as late in ${((nowMs() - clockStart) / 1000).toInt()} s")
            shown = 0
            stop = true
            stream?.close(); stream = null
            lock.withLock2 { queue.clear() }
        }

        private fun waitWhile(cond: () -> Boolean) { while (!stop && cond()) platform.posix.usleep(5_000u) }

        private fun decode(path: String, maxW: Int, maxH: Int, sound: Sounds.Stream?) = memScoped {
            val fmtVar = alloc<CPointerVar<AVFormatContext>>()
            if (avformat_open_input(fmtVar.ptr, path, null, null) != 0) { Log.i("video: can't open $path"); return@memScoped }
            val fmt = fmtVar.value!!
            try {
                if (avformat_find_stream_info(fmt, null) < 0) return@memScoped
                val vi = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, null, 0)
                if (vi < 0) { Log.i("video: no picture in $path"); return@memScoped }
                val ai = if (sound != null) av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, vi, null, 0) else -1
                val vst = fmt.pointed.streams!![vi]!!.pointed
                val vctx = openCodec(vst) ?: return@memScoped
                val actx = if (ai >= 0) openCodec(fmt.pointed.streams!![ai]!!.pointed) else null
                val vtb = vst.time_base.num.toDouble() / vst.time_base.den
                val pkt = av_packet_alloc()!!
                val frame = av_frame_alloc()!!
                // swscale: rebuilt when the picture's size or format changes
                var sws: CPointer<SwsContext>? = null
                var swsKey = ""
                var outW = 0; var outH = 0; var aspect = 1f
                val dst = allocArray<CPointerVar<UByteVar>>(4)
                val dstLines = allocArray<IntVar>(4)
                var buf: CPointer<UByteVar>? = null
                // swresample: whatever the file has -> 48 kHz mono 16-bit
                var swr: CPointer<SwrContext>? = null
                if (actx != null) {
                    val swrVar = alloc<CPointerVar<SwrContext>>()
                    val mono = alloc<AVChannelLayout>()
                    av_channel_layout_default(mono.ptr, 1)
                    if (swr_alloc_set_opts2(swrVar.ptr, mono.ptr, AV_SAMPLE_FMT_S16, 48000, actx.pointed.ch_layout.ptr,
                            actx.pointed.sample_fmt, actx.pointed.sample_rate, 0, null) == 0 && swr_init(swrVar.value) == 0) swr = swrVar.value
                }
                val pcmOut = allocArray<CPointerVar<UByteVar>>(1)
                var pcmBuf = ShortArray(0)

                fun takeVideo() {
                    while (!stop && avcodec_receive_frame(vctx, frame) == 0) {
                        val f = frame.pointed
                        val key = "${f.width}x${f.height}/${f.format}"
                        if (key != swsKey) {
                            swsKey = key
                            sws?.let { sws_freeContext(it) }
                            // the picture's shape on screen (sample aspect ratio applied), fitted into maxW x maxH
                            val sar = f.sample_aspect_ratio.let { if (it.num > 0 && it.den > 0) it.num.toFloat() / it.den else 1f }
                            aspect = f.width * sar / f.height
                            val k = minOf(1f, minOf(maxW.toFloat() / (f.height * aspect), maxH.toFloat() / f.height))
                            outH = maxOf(2, (f.height * k).toInt() and 1.inv()); outW = maxOf(2, (outH * aspect).toInt() and 1.inv())
                            sws = sws_getContext(f.width, f.height, f.format, outW, outH, AV_PIX_FMT_RGBA, 2 /* SWS_BILINEAR */, null, null, null)
                            buf?.let { nativeHeap.free(it) }
                            buf = nativeHeap.allocArray(outW * outH * 4)
                            dst[0] = buf; dstLines[0] = outW * 4
                        }
                        val s = sws ?: continue
                        sws_scale(s, f.data.reinterpret(), f.linesize, 0, f.height, dst.reinterpret(), dstLines)
                        val size = outW * outH * 4
                        val rgba = lock.withLock2 { spare.removeLastOrNull()?.takeIf { it.size == size } } ?: ByteArray(size)
                        rgba.usePinned { platform.posix.memcpy(it.addressOf(0), buf, size.convert()) }
                        val ts = f.best_effort_timestamp.takeIf { it != Long.MIN_VALUE } ?: f.pts
                        val pts = if (ts == Long.MIN_VALUE) 0.0 else ts * vtb
                        waitWhile { lock.withLock2 { queue.size >= AHEAD } }
                        lock.withLock2 { queue.addLast(pts to VideoFrame(outW, outH, rgba, aspect)) }
                    }
                }
                fun takeAudio() {
                    val a = actx ?: return
                    while (!stop && avcodec_receive_frame(a, frame) == 0) {
                        val r = swr ?: continue
                        val f = frame.pointed
                        val room = swr_get_out_samples(r, f.nb_samples).coerceAtLeast(f.nb_samples) + 64
                        if (pcmBuf.size < room) pcmBuf = ShortArray(room)
                        val n = pcmBuf.usePinned { p ->
                            pcmOut[0] = p.addressOf(0).reinterpret()
                            swr_convert(r, pcmOut, room, f.extended_data, f.nb_samples)
                        }
                        // never held up by sound that isn't playing (no output device, or the system's sound is broken):
                        // wait a moment for room, then push anyway; the stream drops what is more than a second old
                        if (n > 0) { val until = nowMs() + 100; waitWhile { sound?.live == true && sound.queuedMs > AUDIO_AHEAD_MS && nowMs() < until }; sound?.push(pcmBuf.copyOf(n)) }
                    }
                }

                while (!stop && av_read_frame(fmt, pkt) >= 0) {
                    val idx = pkt.pointed.stream_index
                    if (idx == vi) { if (avcodec_send_packet(vctx, pkt) >= 0) takeVideo() }
                    else if (idx == ai && actx != null) { if (avcodec_send_packet(actx, pkt) >= 0) takeAudio() }
                    av_packet_unref(pkt)
                }
                if (!stop) { avcodec_send_packet(vctx, null); takeVideo() }
                sws?.let { sws_freeContext(it) }
                buf?.let { nativeHeap.free(it) }
                swr?.let { val v = alloc<CPointerVar<SwrContext>>(); v.value = it; swr_free(v.ptr) }
                val fv = alloc<CPointerVar<AVFrame>>(); fv.value = frame; av_frame_free(fv.ptr)
                val pv = alloc<CPointerVar<AVPacket>>(); pv.value = pkt; av_packet_free(pv.ptr)
                for (c in listOfNotNull(vctx, actx)) { val cv = alloc<CPointerVar<AVCodecContext>>(); cv.value = c; avcodec_free_context(cv.ptr) }
            } finally { avformat_close_input(fmtVar.ptr) }
        }
    }

    companion object {
        fun openCodec(st: AVStream): CPointer<AVCodecContext>? {
            val par = st.codecpar ?: return null
            val codec = avcodec_find_decoder(par.pointed.codec_id) ?: run { Log.i("video: no decoder for codec ${par.pointed.codec_id}"); return null }
            val ctx = avcodec_alloc_context3(codec) ?: return null
            if (avcodec_parameters_to_context(ctx, par) < 0) return null
            ctx.pointed.thread_count = 0 // FFmpeg picks (one per core)
            if (avcodec_open2(ctx, codec, null) < 0) return null
            return ctx
        }

        /** Pictures kept ready (a fraction of a second; each is the shown size in RGBA). */
        private const val AHEAD = 6
        /** Sound kept queued in the mixer. */
        private const val AUDIO_AHEAD_MS = 300.0
    }
}
