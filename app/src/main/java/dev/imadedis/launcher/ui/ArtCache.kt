package dev.imadedis.launcher.ui

import dev.imadedis.io.inputStream
import dev.imadedis.io.outputStream
import dev.imadedis.i18n.locale
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.imadedis.Log
import android.util.LruCache
import dev.imadedis.art.Face
import dev.imadedis.art.ShelfLook
import dev.imadedis.art.Shells
import dev.imadedis.library.Look
import dev.imadedis.library.Money
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads and caches launcher pictures off the main thread. Everything is downsampled on load to
 * at most [MAX_ART] px on the long side (oversized PNGs strobed on the Retroid's GPU), and the
 * cache is bounded by bytes.
 *
 * Loading order: what the shelf drew in its latest frame first, nearest the selected cart first
 * ([newFrame], [hint]); older requests wait. Finished carts can also be kept on disk ([stored]),
 * so Shelf Life drawing (200-330 ms a wrapped cart on the Retroid) happens once, not every visit.
 */
class ArtCache(private val assets: AssetManager, private val font: Typeface, private val store: (() -> File)? = null,
               private val onLoaded: () -> Unit) {
    private val cache = object : LruCache<String, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private class Job(val key: String, val load: () -> Bitmap?, var frame: Long, var dist: Float, val seq: Long)
    private val lock = Object()
    /** Queued or loading. */
    private val pending = HashSet<String>()
    /** Queued, not started yet (guarded by [lock]). */
    private val jobs = HashMap<String, Job>()
    private val failed = HashSet<String>()
    private var seq = 0L
    private val main = Handler(Looper.getMainLooper())

    /** The shelf's frame counter; requests from the latest frame go first. Main thread. */
    @Volatile var frame = 0L
        private set
    /** Distance from the selected cart of the item being drawn (0 = it, or not a shelf request). Main thread. */
    @Volatile var hint = 0f

    fun newFrame() { frame++ }

    init {
        repeat(THREADS) { n ->
            Thread({ work() }, "IMadeDisArt$n").apply { isDaemon = true }.start()
        }
    }

    private fun work() {
        while (true) {
            val j = synchronized(lock) {
                while (jobs.isEmpty()) lock.wait()
                val best = jobs.values.minWith(compareByDescending<Job> { it.frame }.thenBy { it.dist }.thenBy { it.seq })
                jobs.remove(best.key)
                best
            }
            val b = try { j.load() } catch (e: Throwable) { Log.w(TAG, "art ${j.key}: $e"); null }
            synchronized(lock) { pending -= j.key; if (b == null) failed += j.key }
            if (b != null) { cache.put(j.key, b); main.post(onLoaded) }
        }
    }

    /** Returns the bitmap if ready; otherwise starts loading it and returns null. */
    fun get(key: String, load: () -> Bitmap?): Bitmap? {
        cache.get(key)?.let { return it }
        synchronized(lock) {
            jobs[key]?.let { it.frame = frame; it.dist = hint; return null } // still queued: bring it forward
            if (key in pending || key in failed) return null
            pending += key
            jobs[key] = Job(key, load, frame, hint, seq++)
            lock.notify()
        }
        return null
    }

    fun clearFailures() = synchronized(lock) { failed.clear() }

    // ------------------------------------------------------------------ disk store
    /**
     * A finished picture kept on disk under `key` (which must change whenever the picture would):
     * read back if there, else made and written. Raw pixels, deflated at the fastest level, so
     * reading back costs about as much as reading a plain cart and the picture is unchanged.
     */
    /** Nothing queued or loading. */
    val idle get() = synchronized(lock) { pending.isEmpty() }

    /** Already on disk under `key`. */
    fun isStored(key: String) = storeDir?.let { File(it, sha1(key)).isFile } ?: true

    /** Put a picture on disk ahead of time (not in memory). True if it was made now. */
    fun prepare(key: String, make: () -> Bitmap?): Boolean {
        if (isStored(key)) return false
        return stored(key, make) != null
    }

    private val storeDir by lazy { store?.invoke() } // first used on a loader thread

    fun stored(key: String, make: () -> Bitmap?): Bitmap? {
        val dir = storeDir ?: return make()
        val f = File(dir, sha1(key))
        try { readStored(f)?.let { f.setLastModified(System.currentTimeMillis()); return it } }
        catch (e: Exception) { Log.w(TAG, "stored $key: $e"); f.delete() }
        val b = make() ?: return null
        if (b.config == Bitmap.Config.ARGB_8888) try { writeStored(dir, f, b) } catch (e: Exception) { Log.w(TAG, "store $key: $e") }
        return b
    }

    private fun readStored(f: File): Bitmap? {
        if (!f.isFile) return null
        DataInputStream(BufferedInputStream(f.inputStream(), 1 shl 16)).use { d ->
            if (d.readInt() != STORE_MAGIC) return null
            val w = d.readInt(); val h = d.readInt()
            if (w !in 1..4096 || h !in 1..4096) return null
            val px = ByteArray(w * h * 4)
            val inf = Inflater()
            try { DataInputStream(InflaterInputStream(d, inf, 1 shl 16)).readFully(px) } finally { inf.end() }
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(px)) }
        }
    }

    private fun writeStored(dir: File, f: File, b: Bitmap) {
        val px = ByteBuffer.allocate(b.byteCount)
        b.copyPixelsToBuffer(px) // premultiplied, as copyPixelsFromBuffer takes it back
        dir.mkdirs()
        val tmp = File(dir, ".${f.name}.${Thread.currentThread().id}.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp.toJava()), 1 shl 16)).use { d ->
            d.writeInt(STORE_MAGIC); d.writeInt(b.width); d.writeInt(b.height)
            val def = Deflater(Deflater.BEST_SPEED)
            try {
                val z = DeflaterOutputStream(d, def, 1 shl 16)
                z.write(px.array(), 0, b.byteCount); z.finish()
            } finally { def.end() }
        }
        if (!tmp.renameTo(f)) tmp.delete()
    }

    private fun sha1(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ loaders
    fun file(f: File, maxSide: Int = MAX_ART): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sample(o.outWidth, o.outHeight, maxSide) }
        return BitmapFactory.decodeFile(f.path, opts)?.let { cap(it, maxSide) }
    }

    fun asset(name: String, maxSide: Int = MAX_ART): Bitmap? = try {
        assets.open(dev.imadedis.art.ArtSet.path(name)).use { BitmapFactory.decodeStream(it) }?.let { cap(it, maxSide) }
    } catch (_: Exception) { null }

    fun wallpaper(bytes: ByteArray, w: Int, h: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= w && o.outHeight / (s * 2) >= h) s *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** A cart or disc for a game with no picture: the system's blank shell with the name on its label. */
    fun nameCart(system: String, name: String, plastic: dev.imadedis.library.CartColours.Plastic? = null): Bitmap {
        val (kind, systemTint) = Shells.shellFor(system)
        val tint = plastic?.rgb ?: systemTint
        val label = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val c = Canvas(label)
        c.drawColor(Color.rgb(0x22, 0x22, 0x26))
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xf6, 0xf4, 0xef); typeface = font; textSize = 40f; textLocale = dev.imadedis.i18n.Tr.locale
        }
        if (kind == "disc") { discLabel(c, tp, name); return cap(premultiplied(Shells.composite(assets, kind, tint, label, "stretch", 0.5, 0.5, plastic?.finish ?: dev.imadedis.library.CartColours.Finish.SOLID)), MAX_ART) }
        val margin = 18
        val width = 320 - margin * 2
        // shrink until the longest word fits on a line, so words are not broken ("ПРИЛОЖЕНИЯ")
        val longest = name.split(' ').maxByOrNull { tp.measureText(it) } ?: name
        while (tp.textSize > 22f && tp.measureText(longest) > width) tp.textSize -= 2f
        var layout: StaticLayout
        do {
            layout = StaticLayout.Builder.obtain(name, 0, name.length, tp, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(4)
                .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            if (layout.height <= 320 - margin * 2 || tp.textSize <= 22f) break
            tp.textSize -= 4f
        } while (true)
        c.save()
        c.translate(margin.toFloat(), (320 - layout.height) / 2f)
        layout.draw(c)
        c.restore()
        return cap(premultiplied(Shells.composite(assets, kind, tint, label, "stretch", 0.5, 0.5, plastic?.finish ?: dev.imadedis.library.CartColours.Finish.SOLID)), MAX_ART)
    }

    /**
     * A disc's name goes round the hole, as the shared CartText does on the Linux builds: up to two
     * lines in the band above the hub, the rest in the band below (it used to be centred over the hole).
     */
    private fun discLabel(c: Canvas, tp: TextPaint, name: String) {
        val size = 320f; val margin = 62; val width = 320 - margin * 2
        tp.textSize = 34f
        val longest = name.split(' ').maxByOrNull { tp.measureText(it) } ?: name
        while (tp.textSize > 22f && tp.measureText(longest) > width) tp.textSize -= 2f
        var layout: StaticLayout
        while (true) {
            layout = StaticLayout.Builder.obtain(name, 0, name.length, tp, width).setMaxLines(4)
                .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            val lineH = tp.fontSpacing
            if (minOf(layout.lineCount, 2) * lineH <= size * 0.21f || tp.textSize <= 22f) break
            tp.textSize -= 4f
        }
        val lines = (0 until layout.lineCount).map { i ->
            val end = layout.getEllipsisStart(i).takeIf { it > 0 }?.let { layout.getLineStart(i) + it }
            name.substring(layout.getLineStart(i), end ?: layout.getLineEnd(i)).trim() + (if (end != null) "…" else "")
        }.filter { it.isNotEmpty() }
        val top = lines.take(if (lines.size <= 2) lines.size else (lines.size + 1) / 2)
        val fm = tp.fontMetrics; val lineH = tp.fontSpacing
        fun block(ls: List<String>, centreY: Float) {
            var y = centreY - ls.size * lineH / 2f
            for (l in ls) { c.drawText(l, (size - tp.measureText(l)) / 2f, y + (lineH - fm.bottom - fm.top) / 2f, tp); y += lineH }
        }
        block(top, size * 0.195f)
        if (lines.size > top.size) block(lines.drop(top.size), size * 0.805f)
    }

    /** An app's icon fitted whole on the Android Apps cart, as IMadeDis Web does for imported apps. */
    fun iconCart(icon: Bitmap): Bitmap {
        val (kind, tint) = Shells.shellFor("androidapps")
        return cap(premultiplied(Shells.composite(assets, kind, tint, Shells.flatten(icon), "contain", 0.5, 0.5)), MAX_ART)
    }

    /**
     * Shelf Life: draw wrap/dust/wear into a cart. Effects are sized for Fragile's ~360 px carts,
     * so bigger pictures are brought down to that first (our composites already are).
     */
    /**
     * `caseLayout`: the disc on its jewel case canvas (ShelfLook.JEWEL_W x JEWEL_H of the disc),
     * with the case drawn when wrapped. On by default for wrapped discs; the tear-off asks for it
     * unwrapped too, so the bare disc lines up with the case and film torn off it.
     */
    fun kept(base: Bitmap, system: String, look: Look, seed: Long, money: Money, fragileSize: Boolean = true,
             caseLayout: Boolean = look.wrap && isDisc(system)): Bitmap {
        if (look.plain && !caseLayout) return base
        // consoles are shown bigger than carts: keep their resolution (finer specks, no blur)
        var face = toFace(if (fragileSize) fragileScale(base) else base)
        val label = Shells.labelRectFor(assets, system, face.w, face.h)
        if (caseLayout) face = ShelfLook.caseCanvas(face)
        ShelfLook.apply(face, look, seed, if (caseLayout) null else label, money, ::textCoverage, jewel = caseLayout)
        return toBitmap(face)
    }

    /** The packaging alone (film, and for a disc its jewel case), for the tear-off; same layout as [kept]'s output. */
    fun film(base: Bitmap, system: String, seed: Long, money: Money): Bitmap {
        val disc = isDisc(system)
        var face = toFace(fragileScale(base))
        if (disc) face = ShelfLook.caseCanvas(face)
        return toBitmap(ShelfLook.filmOf(face, seed, money, ::textCoverage, jewel = disc))
    }

    fun isDisc(system: String) = Shells.shellFor(system).first == "disc"

    /**
     * The opened back of a cart: Fragile's board for the system, the ROM chip printed with the
     * title, and the hand-written play-time sticker when there is play time. Null for systems
     * Fragile has no board for.
     */
    fun board(system: String, stem: String, playText: String?, seed: Long): Bitmap? {
        val kind = Shells.shellFor(system).first
        val (file, chip) = when (kind) {
            "gba" -> "board" to intArrayOf(61, 48, 71, 90)
            "gb", "gbc" -> "gb_board_empty" to null
            "nds" -> "nds_board" to intArrayOf(52, 92, 126, 78)
            "nes" -> "nes_board" to intArrayOf(52, 145, 92, 70)
            "snes" -> "snes_board" to intArrayOf(116, 62, 128, 56)
            "disc" -> "disc_board" to null
            "n64" -> "n64_board" to intArrayOf(196, 112, 104, 62)
            "n3ds" -> "n3ds_board" to intArrayOf(56, 104, 200, 104)
            "vita" -> "vita_board" to null
            "switch" -> "switch_board" to null
            else -> return null
        }
        val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        var b = assets.open(dev.imadedis.art.ArtSet.path("boards/$file.png")).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        if (kind in dev.imadedis.art.CartArt.MASKED_BOARDS) b = maskedBy(b, "shells/${kind}_neutral.png") // notched pak, cut corner, tab
        if (chip != null) markChip(b, ShelfLook.romMarking(stem), chip)
        if (playText == null) return b
        val face = toFace(b)
        ShelfLook.stickerSpot(kind, face.w, face.h)?.let { at ->
            ShelfLook.playSticker(face, at, seed) { w, h -> handCoverage(w, h, playText) }
        }
        return toBitmap(face)
    }

    /** Cut a board to a shell's outline (Fragile's gb_backing). */
    private fun maskedBy(b: Bitmap, shell: String): Bitmap {
        val m = assets.open(dev.imadedis.art.ArtSet.path(shell)).use { BitmapFactory.decodeStream(it) } ?: return b
        if (m.width != b.width || m.height != b.height) return b
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(b, 0f, 0f, null)
        c.drawBitmap(m, 0f, 0f, Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) })
        return out
    }

    /** The chip's printing: light grey capitals, centred, shrunk to fit (Fragile's marking_sized). */
    private fun markChip(b: Bitmap, lines: List<String>, r: IntArray) {
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; color = Color.rgb(0xbd, 0xbd, 0xbd); textAlign = Paint.Align.CENTER }
        val lineH = 13f
        var top = r[1] + max(0f, (r[3] - lineH * lines.size) / 2f)
        for (line in lines) {
            var px = 10f
            p.textSize = px
            while (px > 6f && p.measureText(line) > r[2] - 8) { px -= 0.5f; p.textSize = px }
            val fm = p.fontMetrics
            c.drawText(line, r[0] + r[2] / 2f, top + (lineH - (fm.descent - fm.ascent)) / 2f - fm.ascent, p)
            top += lineH
        }
    }

    /** The sticker's writing in No Smear, laid out as Fragile's sticker_layout: one line, else two. */
    private fun handCoverage(w: Int, h: Int, text: String): IntArray {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = hand; textAlign = Paint.Align.CENTER }
        val maxW = w - 6f; val maxH = h - 2f
        fun lineH(px: Float) = px * 1.02f
        var lines = listOf(text); var px = 17f
        while (px >= 11f) { p.textSize = px; if (p.measureText(text) <= maxW && lineH(px) <= maxH) break; px -= 1f }
        if (px < 11f) {
            val words = text.split(' ').filter { it.isNotEmpty() }
            if (words.size >= 2) {
                p.textSize = 12f
                lines = (1 until words.size).map { k -> listOf(words.take(k).joinToString(" "), words.drop(k).joinToString(" ")) }
                    .minBy { pair -> pair.maxOf { l -> p.measureText(l) } }
                px = 13f
                while (px > 8f) { p.textSize = px; if (lines.all { p.measureText(it) <= maxW } && lineH(px) * 2 <= maxH) break; px -= 1f }
            } else {
                px = 10f
                while (px > 8f) { p.textSize = px; if (p.measureText(text) <= maxW) break; px -= 1f }
            }
        }
        p.textSize = px
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val c = Canvas(bmp)
        val fm = p.fontMetrics
        val lh = lineH(px)
        var y = (h - lh * lines.size) / 2f
        for (l in lines) { c.drawText(l, w / 2f, y + (lh - (fm.descent - fm.ascent)) / 2f - fm.ascent, p); y += lh }
        val bytes = java.nio.ByteBuffer.allocate(w * h)
        bmp.copyPixelsToBuffer(bytes); bmp.recycle()
        val a = bytes.array()
        return IntArray(w * h) { a[it].toInt() and 0xff }
    }

    private val hand: Typeface = try { Typeface.createFromAsset(assets, "theme/NoSmear.ttf") } catch (_: Exception) { font }

    /** Effects are sized for Fragile's ~360 px carts; bigger pictures come down to that first. */
    private fun fragileScale(b: Bitmap): Bitmap {
        if (max(b.width, b.height) <= 420) return b
        val k = 360f / max(b.width, b.height)
        return Bitmap.createScaledBitmap(b, max(1, (b.width * k).roundToInt()), max(1, (b.height * k).roundToInt()), true)
    }

    private fun toFace(b: Bitmap): Face {
        val w = b.width; val h = b.height
        val argb = IntArray(w * h)
        b.getPixels(argb, 0, w, 0, 0, w, h) // unpremultiplied
        val rgba = IntArray(w * h * 4)
        for (i in argb.indices) {
            val c = argb[i]
            rgba[i * 4] = (c shr 16) and 0xff; rgba[i * 4 + 1] = (c shr 8) and 0xff
            rgba[i * 4 + 2] = c and 0xff; rgba[i * 4 + 3] = (c ushr 24) and 0xff
        }
        return Face(w, h, rgba)
    }

    private fun toBitmap(f: Face): Bitmap {
        val argb = IntArray(f.w * f.h)
        for (i in argb.indices)
            argb[i] = (f.rgba[i * 4 + 3] shl 24) or (f.rgba[i * 4] shl 16) or (f.rgba[i * 4 + 1] shl 8) or f.rgba[i * 4 + 2]
        return Bitmap.createBitmap(argb, f.w, f.h, Bitmap.Config.ARGB_8888) // premultiplies
    }

    /** Price-sticker text: centred in the box, in the theme's label font, as coverage 0..255. */
    private fun textCoverage(w: Int, h: Int, text: String, px: Float): IntArray {
        if (w <= 0 || h <= 0) return IntArray(0)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = font; textSize = px; textAlign = Paint.Align.CENTER }
        val fm = p.fontMetrics
        Canvas(bmp).drawText(text, w / 2f, (h - (fm.descent - fm.ascent)) / 2f - fm.ascent, p)
        val bytes = java.nio.ByteBuffer.allocate(w * h)
        bmp.copyPixelsToBuffer(bytes)
        bmp.recycle()
        val a = bytes.array()
        return IntArray(w * h) { a[it].toInt() and 0xff }
    }

    /** Shells works on unpremultiplied pixels (to match Pillow); Canvas only draws premultiplied ones. */
    private fun premultiplied(b: Bitmap): Bitmap {
        if (b.isPremultiplied) return b
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height) // always unpremultiplied ARGB
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888) // premultiplies
    }

    private fun sample(w: Int, h: Int, maxSide: Int): Int {
        var s = 1
        while (max(w, h) / (s * 2) >= maxSide) s *= 2
        return s
    }

    private fun cap(b: Bitmap, maxSide: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= maxSide) return b
        val k = maxSide.toFloat() / m
        return Bitmap.createScaledBitmap(b, max(1, (b.width * k).roundToInt()), max(1, (b.height * k).roundToInt()), true)
    }

    companion object {
        const val MAX_ART = 600
        private const val TAG = "IMadeDisArt"
        private const val THREADS = 4
        private const val STORE_MAGIC = 0x49534331 // "ISC1"
        private const val STORE_LIMIT = 200L * 1024 * 1024
        private const val STORE_TRIM_TO = 150L * 1024 * 1024
        @Volatile private var storeReady = false

        /**
         * The disk store for this install: cacheDir/carts/<APK update time>, so a new IMadeDis
         * (which may draw carts differently) starts afresh. Removes older folders and trims the
         * store to [STORE_TRIM_TO] (least recently used first) when over [STORE_LIMIT]. Do the
         * first call off the main thread.
         */
        fun storeDir(ctx: android.content.Context): File {
            val stamp = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
            val root = File(ctx.cacheDir.toShared(), "carts")
            val dir = File(root, "$stamp${dev.imadedis.art.ArtSet.tag}") // carts drawn with the other art set are not reused
            if (!storeReady) synchronized(this) {
                if (!storeReady) {
                    root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
                    val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
                    var total = files.sumOf { it.length() }
                    if (total > STORE_LIMIT) for (f in files.sortedBy { it.lastModified() }) {
                        if (total <= STORE_TRIM_TO) break
                        total -= f.length(); f.delete()
                    }
                    storeReady = true
                }
            }
            return dir
        }
    }
}
