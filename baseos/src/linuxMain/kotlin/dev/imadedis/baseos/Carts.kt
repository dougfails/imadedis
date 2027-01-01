package dev.imadedis.baseos

import dev.imadedis.art.CartStore
import dev.imadedis.image.Image
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import platform.posix.usleep

/**
 * Cart pictures for the shelf. Each frame the shelf asks for the carts it shows, nearest the
 * selection first ([want]); a worker thread makes the missing ones (from the disk store when they
 * are there, else drawn and stored) in that order, and finished pictures go to the GPU a few per
 * frame ([frame]). Only carts used lately stay as textures, so memory stays small whatever the
 * size of the library.
 */
@OptIn(ObsoleteWorkersApi::class)
class Carts(private val gfx: Gfx, private val store: CartStore, private val keep: Int = 28) {
    private val lock = Lock()
    private var wanted: List<Pair<String, () -> Image?>> = emptyList()
    private var asked = ArrayList<Pair<String, () -> Image?>>()
    private val busy = HashSet<String>()
    private val failed = HashSet<String>()
    private val ready = ArrayList<Pair<String, Image>>()
    /** Keys that are textures now (the worker reads it, so it doesn't make them again). */
    private val uploaded = HashSet<String>()
    private val tex = HashMap<String, Gfx.Texture>()
    private val lastUse = HashMap<String, Long>()
    private var frameNo = 0L
    private val worker = Worker.start(name = "carts")

    init {
        worker.executeAfter(0L) {
            while (true) {
                val job = lock.withLock { wanted.firstOrNull { (k, _) -> k !in busy && k !in failed && k !in uploaded && ready.none { it.first == k } }?.also { busy += it.first } }
                if (job == null) { usleep(15_000u); continue }
                val img = try { store.getOrMake(job.first, job.second) } catch (e: Throwable) { Log.i("cart ${job.first}: $e"); null }
                lock.withLock {
                    busy -= job.first
                    if (img != null) ready += job.first to img else failed += job.first
                }
            }
        }
    }

    /** The cart's texture if it is ready; otherwise it is asked for (in the order of the calls this frame). */
    fun want(key: String, make: () -> Image?): Gfx.Texture? {
        tex[key]?.let { lastUse[key] = frameNo; return it }
        asked += key to make
        return null
    }

    /**
     * Each turn of the main loop (drawn or not): hand the worker the last frame's wishes, upload
     * what's ready, drop textures not used lately. Frames are counted only when one was drawn
     * (it asked for carts), so a still shelf keeps its carts. True when a cart went up to the GPU.
     */
    fun frame(): Boolean {
        val now = asked; asked = ArrayList()
        val drawn = now.isNotEmpty()
        if (drawn) frameNo++
        val done = lock.withLock {
            if (now.isNotEmpty()) wanted = now.distinctBy { it.first }
            val r = ready.take(3); repeat(r.size) { ready.removeAt(0) }; r
        }
        for ((k, img) in done) { tex[k]?.let { gfx.delete(it) }; tex[k] = gfx.texture(img); lastUse[k] = frameNo }
        if (done.isNotEmpty()) lock.withLock { for ((k, _) in done) uploaded += k }
        if (drawn && tex.size > keep) {
            for (k in tex.keys.sortedBy { lastUse[it] ?: 0 }.take(tex.size - keep)) {
                if (frameNo - (lastUse[k] ?: 0) < 2) continue // on screen right now
                gfx.delete(tex.remove(k)!!); lastUse.remove(k)
                lock.withLock { uploaded -= k }
            }
        }
        return done.isNotEmpty()
    }

    /** A texture already on the GPU, without asking for it (an older picture shown while the new one loads). */
    fun peek(key: String): Gfx.Texture? = tex[key]

    /** The cart's texture is on the GPU (an eject can start). */
    fun ready(key: String) = tex.containsKey(key)

    /** True while the worker has nothing to do (for background preparation of the rest). */
    val idle get() = lock.withLock { busy.isEmpty() && wanted.all { (k, _) -> k in tex || k in failed } }
}
