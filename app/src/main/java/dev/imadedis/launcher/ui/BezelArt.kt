package dev.imadedis.launcher.ui

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import dev.imadedis.launcher.Bezels
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** The slot along the bottom: `back` goes behind the cart, `front` over it; the cart is clipped at `mouth` (share of the height). */
class SlotBezel(val name: String, val back: Bitmap?, val front: Bitmap?, val mouth: Float)

object BezelArt {

    /** Build a bezel for a strip of `w` x `h` pixels (the bottom eighth of the screen). */
    fun make(assets: AssetManager, bezels: Bezels, b: Bezels.Bezel, w: Int, h: Int): SlotBezel? {
        if (w <= 0 || h <= 0) return null
        return when (b.name) {
            Bezels.LEATHER -> SlotBezel(b.name, asset(assets, "theme/slot_back_dark.png"), asset(assets, "theme/slot_front_dark.png"), b.mouth)
            Bezels.NONE -> SlotBezel(b.name, null, null, 1f)
            Bezels.DECK -> consoleSlot(w, h).let { SlotBezel(b.name, it, frontOf(it, b.mouth), b.mouth) }
            Bezels.CD -> carCd(w, h).let { SlotBezel(b.name, it, frontOf(it, b.mouth), b.mouth) }
            else -> {
                val pic = try { BitmapFactory.decodeFile(File(bezels.dir, "${b.name}.png").path) } catch (_: Exception) { null } ?: return null
                val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                Canvas(full).drawBitmap(pic, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                SlotBezel(b.name, full, frontOf(full, b.mouth), b.mouth)
            }
        }
    }

    /** One picture of the whole bezel (back with front over it), for previews. */
    fun preview(s: SlotBezel, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); val dst = Rect(0, 0, w, h); val p = Paint(Paint.FILTER_BITMAP_FLAG)
        s.back?.let { c.drawBitmap(it, null, dst, p) }
        s.front?.let { c.drawBitmap(it, null, dst, p) }
        return out
    }

    private fun asset(assets: AssetManager, name: String): Bitmap? =
        try { assets.open(dev.imadedis.art.ArtSet.path(name)).use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    /** The part of a full bezel below the slot line: what the cart disappears behind. */
    private fun frontOf(full: Bitmap, mouth: Float): Bitmap {
        val out = full.copy(Bitmap.Config.ARGB_8888, true)
        val cut = (full.height * mouth).toInt()
        Canvas(out).drawRect(0f, 0f, full.width.toFloat(), cut.toFloat(), Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        return out
    }

    /**
     * IMadeDis's cart slot: the top of a console in dark matte plastic, seen from the front. A
     * raised cartridge bay in the middle with a deep opening (its spring dust flaps showing as
     * two soft lips), the front lip the cart sinks behind at [Bezels.DECK_MOUTH], vent grooves on
     * the left, and a power slider with a red light on the right. No logos or text.
     */
    fun consoleSlot(w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val fw = w.toFloat(); val fh = h.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun shade(top: Float, bottom: Float, a: Int, b: Int) = LinearGradient(0f, top, 0f, bottom, a, b, Shader.TileMode.CLAMP)

        // body: matte charcoal, a little lighter at the top where the light falls
        p.shader = shade(0f, fh, Color.rgb(52, 53, 58), Color.rgb(24, 25, 28))
        c.drawRect(0f, 0f, fw, fh, p); p.shader = null
        // fine plastic speckle
        val rnd = Random(11)
        repeat((w * h / 90).coerceAtMost(40_000)) {
            p.color = if (rnd.nextBoolean()) Color.argb(rnd.nextInt(6, 16), 255, 255, 255) else Color.argb(rnd.nextInt(8, 22), 0, 0, 0)
            c.drawPoint(rnd.nextFloat() * fw, rnd.nextFloat() * fh, p)
        }
        // the top edge: a bright bevel, then a soft shadow line
        p.color = Color.argb(110, 255, 255, 255); p.strokeWidth = max(1f, fh * 0.012f); c.drawLine(0f, p.strokeWidth / 2, fw, p.strokeWidth / 2, p)
        p.shader = shade(fh * 0.02f, fh * 0.12f, Color.argb(70, 255, 255, 255), Color.argb(0, 255, 255, 255))
        c.drawRect(0f, fh * 0.02f, fw, fh * 0.12f, p); p.shader = null

        // the cartridge bay: a raised housing with rounded shoulders
        val bay = RectF(fw * 0.26f, fh * 0.06f, fw * 0.74f, fh * 0.98f)
        val br = fh * 0.16f
        p.color = Color.argb(120, 0, 0, 0)
        c.drawRoundRect(RectF(bay.left - fh * 0.03f, bay.top + fh * 0.04f, bay.right + fh * 0.03f, bay.bottom + fh * 0.02f), br, br, p) // drop shadow
        p.shader = shade(bay.top, bay.bottom, Color.rgb(62, 63, 69), Color.rgb(30, 31, 35))
        c.drawRoundRect(bay, br, br, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1.5f, fh * 0.014f)
        p.shader = shade(bay.top, bay.bottom, Color.argb(120, 255, 255, 255), Color.argb(10, 255, 255, 255))
        c.drawRoundRect(bay, br, br, p); p.shader = null; p.style = Paint.Style.FILL

        // the opening: deep and dark, a touch of light on its far wall, the dust flaps as two soft lips
        val mouth = fh * Bezels.DECK_MOUTH
        val hole = RectF(fw * 0.295f, fh * 0.20f, fw * 0.705f, mouth)
        val hr = fh * 0.06f
        p.shader = shade(hole.top, hole.bottom, Color.rgb(4, 4, 6), Color.rgb(16, 16, 19))
        c.drawRoundRect(hole, hr, hr, p); p.shader = null
        p.color = Color.argb(70, 120, 124, 136)
        c.drawRect(hole.left + hr, hole.top + fh * 0.015f, hole.right - hr, hole.top + fh * 0.03f, p) // far wall catches light
        for (y in listOf(hole.top + (mouth - hole.top) * 0.42f, hole.top + (mouth - hole.top) * 0.62f)) { // dust flaps
            p.shader = shade(y - fh * 0.03f, y + fh * 0.01f, Color.argb(0, 70, 72, 80), Color.argb(90, 70, 72, 80))
            c.drawRect(hole.left + hr * 0.6f, y - fh * 0.03f, hole.right - hr * 0.6f, y + fh * 0.01f, p)
        }
        p.shader = null
        // inner rim: dark above, so the hole reads as recessed
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1.5f, fh * 0.018f); p.color = Color.argb(160, 0, 0, 0)
        c.drawRoundRect(hole, hr, hr, p); p.style = Paint.Style.FILL

        // the front lip the cart disappears behind: a chamfer that catches the light
        val lipH = fh * 0.07f
        p.shader = shade(mouth, mouth + lipH, Color.rgb(96, 98, 106), Color.rgb(46, 47, 52))
        c.drawRect(hole.left - fh * 0.02f, mouth, hole.right + fh * 0.02f, mouth + lipH, p); p.shader = null
        p.color = Color.argb(150, 255, 255, 255); p.strokeWidth = max(1f, fh * 0.01f)
        c.drawLine(hole.left - fh * 0.02f, mouth + p.strokeWidth / 2, hole.right + fh * 0.02f, mouth + p.strokeWidth / 2, p)
        // a small finger notch in the bay's front, below the lip
        p.color = Color.argb(90, 0, 0, 0)
        c.drawRoundRect(RectF(fw * 0.47f, fh * 0.80f, fw * 0.53f, fh * 0.86f), fh * 0.03f, fh * 0.03f, p)

        // vent grooves on the left
        val vx0 = fw * 0.06f; val vx1 = fw * 0.20f
        for (i in 0 until 5) {
            val y = fh * (0.34f + i * 0.11f)
            p.color = Color.argb(150, 0, 0, 0); c.drawRoundRect(RectF(vx0, y, vx1, y + fh * 0.045f), fh * 0.02f, fh * 0.02f, p)
            p.color = Color.argb(45, 255, 255, 255); c.drawRect(vx0 + fh * 0.02f, y + fh * 0.045f, vx1 - fh * 0.02f, y + fh * 0.055f, p)
        }

        // power slider and its red light on the right
        val track = RectF(fw * 0.81f, fh * 0.44f, fw * 0.90f, fh * 0.58f)
        p.color = Color.argb(170, 0, 0, 0); c.drawRoundRect(track, fh * 0.07f, fh * 0.07f, p)
        val knob = RectF(track.left + fh * 0.01f, track.top - fh * 0.05f, track.left + (track.width()) * 0.42f, track.bottom + fh * 0.05f)
        p.shader = shade(knob.top, knob.bottom, Color.rgb(112, 114, 122), Color.rgb(54, 55, 61))
        c.drawRoundRect(knob, fh * 0.04f, fh * 0.04f, p); p.shader = null
        for (k in 1..3) { // grip lines on the knob
            val x = knob.left + knob.width() * k / 4f
            p.color = Color.argb(90, 0, 0, 0); c.drawRect(x - 1f, knob.top + fh * 0.04f, x + 0.5f, knob.bottom - fh * 0.04f, p)
        }
        val led = PointF(fw * 0.935f, fh * 0.51f); val lr = max(2f, fh * 0.035f)
        p.shader = RadialGradient(led.x, led.y, lr * 3.5f, Color.argb(110, 255, 40, 30), Color.argb(0, 255, 40, 30), Shader.TileMode.CLAMP)
        c.drawCircle(led.x, led.y, lr * 3.5f, p); p.shader = null
        p.color = Color.rgb(255, 70, 50); c.drawCircle(led.x, led.y, lr, p)
        p.color = Color.argb(200, 255, 220, 210); c.drawCircle(led.x - lr * 0.3f, led.y - lr * 0.3f, lr * 0.35f, p)
        return out
    }

    /**
     * A car stereo head unit across the strip: brushed black panel, a glossy faceplate with a chrome
     * edge, the CD slit with its chrome lower lip, an amber "CD" display, eject button, preset
     * buttons and two knobs. The slit's bottom edge is at [Bezels.CD_MOUTH] of the height.
     */
    fun carCd(w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val fw = w.toFloat(); val fh = h.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // panel: dark brushed metal
        p.shader = LinearGradient(0f, 0f, 0f, fh, Color.rgb(34, 35, 39), Color.rgb(12, 12, 14), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, fw, fh, p); p.shader = null
        val rnd = Random(7)
        p.strokeWidth = 1f
        repeat((h * 2.2f).toInt()) {
            val y = rnd.nextFloat() * fh
            p.color = Color.argb(rnd.nextInt(8, 22), 255, 255, 255)
            val x0 = rnd.nextFloat() * fw; c.drawLine(x0, y, x0 + fw * (0.1f + rnd.nextFloat() * 0.5f), y, p)
        }
        p.color = Color.argb(90, 255, 255, 255); c.drawLine(0f, 0.5f, fw, 0.5f, p)  // top edge catches the light
        p.color = Color.argb(160, 0, 0, 0); c.drawLine(0f, 1.5f, fw, 1.5f, p)

        // faceplate
        val face = RectF(fw * 0.17f, fh * 0.10f, fw * 0.83f, fh * 0.92f)
        val r = fh * 0.10f
        p.shader = LinearGradient(0f, face.top, 0f, face.bottom, Color.rgb(26, 27, 31), Color.rgb(7, 7, 9), Shader.TileMode.CLAMP)
        c.drawRoundRect(face, r, r, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = max(1.5f, fh * 0.012f)
        p.shader = LinearGradient(0f, face.top, 0f, face.bottom, Color.rgb(205, 209, 216), Color.rgb(92, 95, 102), Shader.TileMode.CLAMP)
        c.drawRoundRect(face, r, r, p); p.shader = null; p.style = Paint.Style.FILL
        // gloss on the upper half
        p.shader = LinearGradient(0f, face.top, 0f, face.centerY(), Color.argb(34, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(face.left + 2, face.top + 2, face.right - 2, face.centerY()), r, r, p); p.shader = null

        // the slit
        val mouth = fh * Bezels.CD_MOUTH
        val gap = max(4f, fh * 0.055f)
        val slit = RectF(fw * 0.31f, mouth - gap, fw * 0.69f, mouth)
        p.color = Color.rgb(46, 47, 52); c.drawRoundRect(RectF(slit.left - 3, slit.top - 3, slit.right + 3, slit.bottom + 3), gap, gap, p) // recess
        p.color = Color.BLACK; c.drawRoundRect(slit, gap / 2, gap / 2, p)
        p.shader = LinearGradient(0f, mouth, 0f, mouth + max(2f, fh * 0.025f), Color.rgb(222, 226, 232), Color.rgb(110, 114, 122), Shader.TileMode.CLAMP)
        c.drawRect(slit.left, mouth, slit.right, mouth + max(2f, fh * 0.025f), p); p.shader = null // chrome lower lip

        // preset buttons under the slit
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(160, 164, 172); textAlign = Paint.Align.CENTER; textSize = fh * 0.11f; typeface = Typeface.DEFAULT_BOLD }
        val by = fh * 0.62f; val bh = fh * 0.17f
        val bw = (slit.width() - 5 * fw * 0.008f) / 6f
        for (i in 0 until 6) {
            val x = slit.left + i * (bw + fw * 0.008f)
            val br = RectF(x, by, x + bw, by + bh)
            p.shader = LinearGradient(0f, br.top, 0f, br.bottom, Color.rgb(44, 45, 50), Color.rgb(20, 20, 23), Shader.TileMode.CLAMP)
            c.drawRoundRect(br, bh * 0.25f, bh * 0.25f, p); p.shader = null
            c.drawText("${i + 1}", br.centerX(), br.centerY() + label.textSize * 0.36f, label)
        }

        // amber display, left of the slit
        val lcd = RectF(fw * 0.245f, fh * 0.26f, fw * 0.298f, fh * 0.52f)
        p.color = Color.rgb(24, 14, 4); c.drawRoundRect(lcd, fh * 0.03f, fh * 0.03f, p)
        val amber = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 178, 64); textAlign = Paint.Align.CENTER; textSize = lcd.height() * 0.62f
            typeface = Typeface.MONOSPACE; setShadowLayer(lcd.height() * 0.15f, 0f, 0f, Color.argb(180, 255, 150, 40))
        }
        c.drawText("CD", lcd.centerX(), lcd.centerY() + amber.textSize * 0.36f, amber)

        // eject, right of the slit
        val ej = RectF(fw * 0.705f, fh * 0.24f, fw * 0.745f, fh * 0.52f)
        p.shader = LinearGradient(0f, ej.top, 0f, ej.bottom, Color.rgb(52, 53, 58), Color.rgb(22, 22, 25), Shader.TileMode.CLAMP)
        c.drawRoundRect(ej, fh * 0.04f, fh * 0.04f, p); p.shader = null
        p.color = Color.rgb(190, 194, 200)
        val tw = ej.width() * 0.36f; val th = ej.height() * 0.26f; val tx = ej.centerX(); val ty = ej.top + ej.height() * 0.24f
        c.drawPath(Path().apply { moveTo(tx, ty); lineTo(tx + tw / 2, ty + th); lineTo(tx - tw / 2, ty + th); close() }, p)
        c.drawRect(tx - tw / 2, ty + th * 1.3f, tx + tw / 2, ty + th * 1.6f, p)

        // knobs at both ends of the faceplate
        for (kx in listOf(fw * 0.205f, fw * 0.795f)) {
            val kr = min(fh * 0.27f, fw * 0.022f); val ky = fh * 0.50f
            p.shader = RadialGradient(kx - kr * 0.3f, ky - kr * 0.35f, kr * 1.3f, Color.rgb(120, 123, 130), Color.rgb(18, 18, 21), Shader.TileMode.CLAMP)
            c.drawCircle(kx, ky, kr, p); p.shader = null
            p.style = Paint.Style.STROKE; p.strokeWidth = max(1f, kr * 0.08f); p.color = Color.rgb(150, 154, 162)
            c.drawCircle(kx, ky, kr, p); p.style = Paint.Style.FILL
            p.color = Color.rgb(220, 224, 230); c.drawRect(kx - kr * 0.06f, ky - kr * 0.85f, kx + kr * 0.06f, ky - kr * 0.45f, p)
        }
        // small blue power LED
        p.color = Color.rgb(70, 150, 255); p.setShadowLayer(fh * 0.04f, 0f, 0f, Color.rgb(70, 150, 255))
        c.drawCircle(fw * 0.271f, fh * 0.70f, max(1.5f, fh * 0.018f), p); p.clearShadowLayer()
        return out
    }
}
