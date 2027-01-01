package dev.imadedis.baseos

/** BaseOS has no video decoder: no screensaver (agreed RG SP trim). */
actual class VideoPlayer actual constructor() {
    actual val available = false
    actual fun open(path: String, maxW: Int, maxH: Int, sound: Sounds?) = false
    actual fun frame(aheadMs: Double): VideoFrame? = null
    actual val ended = true
    actual fun recycle(f: VideoFrame) {}
    actual fun close() {}
}
