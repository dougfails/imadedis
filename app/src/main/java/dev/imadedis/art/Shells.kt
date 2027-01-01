package dev.imadedis.art

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import dev.imadedis.image.Image

/**
 * Android's face of the shared cart compositing ([ShellArt], common Kotlin): the same calls as
 * before, taking and giving Bitmaps. Asset pictures are decoded by BitmapFactory (unpremultiplied,
 * through [ArtSet] for the art set) and scaled with Android's own filtering, so carts look as they
 * did. flatten/resize stay Bitmap helpers for wallpapers and uploads.
 */
object Shells {
    val SHELLS get() = ShellArt.SHELLS
    val SYSTEMS get() = ShellArt.SYSTEMS
    val NAMES get() = ShellArt.NAMES
    val FIT_MODES get() = ShellArt.FIT_MODES
    private val PAPER = ShellArt.PAPER

    fun shellFor(system: String): Pair<String, Int> = ShellArt.shellFor(system)
    fun clearCache() = ShellArt.clearCache()
    fun rgb(r: Int, g: Int, b: Int) = ShellArt.rgb(r, g, b)

    /** The asset pictures ShellArt asks for, from this app's assets. */
    private class Assets(private val assets: AssetManager) : ArtAssets {
        override fun image(name: String): Image? {
            val opts = BitmapFactory.Options().apply {
                inPremultiplied = false // keep RGB of transparent pixels, like Pillow
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = assets.open(ArtSet.path(name)).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            return bmp.toImage().also { bmp.recycle() }
        }
        // createScaledBitmap draws through a Canvas, which needs an ordinary (premultiplied) bitmap
        override fun scale(src: Image, w: Int, h: Int): Image =
            resize(Bitmap.createBitmap(src.p, 0, src.w, src.w, src.h, Bitmap.Config.ARGB_8888), w, h).toImage()
    }

    private var assetsFor: Pair<AssetManager, ArtAssets>? = null
    private fun art(a: AssetManager): ArtAssets = assetsFor?.takeIf { it.first === a }?.second ?: Assets(a).also { assetsFor = a to it }

    fun labelRectFor(assets: AssetManager, system: String, w: Int, h: Int): IntArray? = ShellArt.labelRectFor(art(assets), system, w, h)
    fun labelArea(assets: AssetManager, system: String) = ShellArt.labelArea(art(assets), system)
    fun blankShell(assets: AssetManager, system: String, plastic: dev.imadedis.library.CartColours.Plastic?) = ShellArt.blankShell(art(assets), system, plastic)

    fun composite(assets: AssetManager, kind: String, tint: Int, art: Bitmap,
                  mode: String = "cover", fx: Double = 0.5, fy: Double = 0.5,
                  finish: dev.imadedis.library.CartColours.Finish = dev.imadedis.library.CartColours.Finish.SOLID): Bitmap =
        ShellArt.composite(art(assets), kind, tint, art.toImage(), mode, fx, fy, finish).toBitmap()

    /** Opaque copy with transparent areas turned into label paper. */
    fun flatten(art: Bitmap, paper: Int = PAPER): Bitmap {
        val out = Bitmap.createBitmap(art.width, art.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(paper)
        c.drawBitmap(art, 0f, 0f, null)
        return out
    }

    /** Good-quality resize without Lanczos: halve while possible, then one bilinear pass. */
    fun resize(src: Bitmap, w: Int, h: Int): Bitmap {
        var cur = src
        while (cur.width / 2 >= w && cur.height / 2 >= h) {
            val next = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
            if (cur !== src) cur.recycle()
            cur = next
        }
        if (cur.width == w && cur.height == h) return if (cur === src) src.copy(Bitmap.Config.ARGB_8888, false) else cur
        val out = Bitmap.createScaledBitmap(cur, w, h, true)
        if (cur !== src) cur.recycle()
        return out
    }
}

/** Unpremultiplied ARGB pixels of a Bitmap. */
fun Bitmap.toImage(): Image = Image(width, height, IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) })

/** An unpremultiplied Bitmap of the pixels (convert with premultiplied() before drawing on a Canvas). */
fun Image.toBitmap(): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
    isPremultiplied = false
    setPixels(p, 0, w, 0, 0, w, h)
}
