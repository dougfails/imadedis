package dev.imadedis.art

import dev.imadedis.library.Look
import dev.imadedis.library.Money
import dev.imadedis.library.ShelfLevels
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shelf Life drawn into a cart's face: wear, stains, worn labels, the scored insert end,
 * shrink wrap with its price sticker, and dust over everything. A line-by-line port of
 * Fragile's crates/slot-ui/src/shelf_life.rs (fragilesilver/slot-fragile, GPL-3.0-or-later).
 * Everything comes from a seed taken from the game's name, so a cart always looks the same.
 * Pure Kotlin: pixels are an IntArray of r,g,b,a (0..255, unpremultiplied), 4 per pixel.
 * Sizes are in Fragile's pixels, which match the ~300-360 px carts IMadeDis Web composites.
 */
class Face(val w: Int, val h: Int, val rgba: IntArray)

/** Text coverage for price stickers: a w*h array of 0..255, the text centred in the box. */
typealias TextCoverage = (w: Int, h: Int, text: String, px: Float) -> IntArray

object ShelfLook {
    private const val FILM_SLACK = 5
    private const val WRAP_SALT = 0x5ea1L

    /** Draw how the cart has been kept. `label` = [x, y, w, h] of the label on the face, if known. */
    fun apply(face: Face, look: Look, seed: Long, label: IntArray?, money: Money, text: TextCoverage?, jewel: Boolean = false) {
        if (look.plain || face.w == 0 || face.h == 0) return
        if (look.wear > 0) {
            val level = min(look.wear, ShelfLevels.MAX_WEAR)
            val lab = label?.takeIf { it[2] > 8 && it[3] > 8 }
            wear(face, level, seed)
            if (level >= 4) stains(face, seed xor 0x57a1, lab)
            if (lab != null) wornLabel(face, level, seed, lab)
            insertEnd(face, level, seed)
        }
        // The owner's heart goes on the cart itself, under any film, clear of where the price tag sits.
        if (look.heart) heartSticker(face, seed, label, if (look.wrap) priceRect(face, seed xor WRAP_SALT, jewel) else null)
        if (look.wrap) {
            // an unplayed disc sits in a clear jewel case, and the film goes round the case
            if (jewel) jewelCase(face)
            wrap(face, seed xor WRAP_SALT, money, text, if (jewel) JEWEL_SOLID else SOLID)
        }
        // Dust settles on whatever is outermost, the film included.
        if (look.dust > 0) dust(face, min(look.dust, ShelfLevels.MAX_DUST), seed xor 0xd057)
    }

    // ------------------------------------------------------------------ noise
    private fun hash(seed: Long, x: Long, y: Long): Long {
        var h = seed xor (x * -0x61c8864680b583ebL) xor (y * -0x3d4d51c2d82b14b1L) // 0x9e3779b97f4a7c15, 0xc2b2ae3d27d4eb4f
        h = h xor (h ushr 31)
        h *= -0x40a7b892e31b1a47L // 0xbf58476d1ce4e5b9
        h = h xor (h ushr 29)
        h *= -0x6b2fb644ecceee15L // 0x94d049bb133111eb
        return h xor (h ushr 32)
    }

    private fun unit(seed: Long, x: Long, y: Long): Float =
        remU(hash(seed, x, y), 1_000_000L).toFloat() / 1_000_000f

    private fun unit(seed: Long, x: Int, y: Int) = unit(seed, x.toLong(), y.toLong())

    private class Field(seed: Long, w: Int, h: Int, val cell: Float) {
        val cols = (w / cell).toInt() + 2
        val rows = (h / cell).toInt() + 2
        val vals = FloatArray(cols * rows).also { v ->
            for (y in 0 until rows) for (x in 0 until cols) v[y * cols + x] = unit(seed, x.toLong(), y.toLong())
        }

        fun at(x: Int, y: Int): Float {
            val fx = x / cell; val fy = y / cell
            val ix = fx.toInt(); val iy = fy.toInt()
            val tx = fx - ix; val ty = fy - iy
            val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
            val i = iy * cols + ix
            val a = vals[i]; val b = vals[i + 1]; val c = vals[i + cols]; val d = vals[i + cols + 1]
            val top = a + (b - a) * sx; val bottom = c + (d - c) * sx
            return top + (bottom - top) * sy
        }
    }

    private fun smooth(seed: Long, x: Float, y: Float, cell: Float): Float {
        val fx = x / cell; val fy = y / cell
        val ix = floor(fx).toLong(); val iy = floor(fy).toLong()
        val tx = fx - ix; val ty = fy - iy
        val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
        val a = unit(seed, ix, iy); val b = unit(seed, ix + 1, iy)
        val c = unit(seed, ix, iy + 1); val d = unit(seed, ix + 1, iy + 1)
        val top = a + (b - a) * sx; val bottom = c + (d - c) * sx
        return top + (bottom - top) * sy
    }

    private fun mix(px: IntArray, at: Int, to: IntArray, amount: Float) {
        if (amount.isNaN() || amount <= 0f) return
        val k = min(amount, 1f)
        for (c in 0 until 3) {
            val v = px[at + c] + (to[c] - px[at + c]) * k
            px[at + c] = v.roundToInt().coerceIn(0, 255)
        }
    }

    private fun rgb(r: Int, g: Int, b: Int) = intArrayOf(r, g, b)
    private val BLACK = rgb(0, 0, 0)
    private val WHITE = rgb(255, 255, 255)

    /** Chessboard distance of each solid pixel from the outline, up to max (255 = not solid). */
    private fun edgeDistance(face: Face, max: Int): IntArray {
        val w = face.w; val h = face.h
        val cap = min(max + 1, 254)
        val d = IntArray(w * h) { if (face.rgba[it * 4 + 3] >= 128) cap else 0 }
        fun at(x: Int, y: Int) = if (x < 0 || y < 0 || x >= w || y >= h) 0 else d[y * w + x]
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (d[i] == 0) continue
            val near = minOf(at(x - 1, y), at(x - 1, y - 1), at(x, y - 1), at(x + 1, y - 1))
            d[i] = min(d[i], near + 1)
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            if (d[i] == 0) continue
            val near = minOf(at(x + 1, y), at(x + 1, y + 1), at(x, y + 1), at(x - 1, y + 1))
            d[i] = min(d[i], near + 1)
        }
        for (i in d.indices) d[i] = if (d[i] == 0) 255 else min(d[i], cap)
        return d
    }

    // ------------------------------------------------------------------ dust
    private val DUST = rgb(196, 188, 172)
    private val SPECK = rgb(226, 220, 206)
    private val GRIME = rgb(92, 86, 76)

    private fun dust(face: Face, level: Int, seed: Long) {
        val w = face.w; val h = face.h; val px = face.rgba
        val haze = floatArrayOf(0f, 0.11f, 0.27f, 0.44f)[level]
        val specks = floatArrayOf(0f, 0.007f, 0.028f, 0.06f)[level]
        val broad = Field(seed, w, h, 22f); val fine = Field(seed xor 1, w, h, 7f)
        for (y in 0 until h) {
            // Dust settles thickest along the top, where a standing cart catches it.
            val settle = 1.25f - 0.55f * (y.toFloat() / h)
            for (x in 0 until w) {
                val at = (y * w + x) * 4
                if (px[at + 3] == 0) continue
                val cloud = 0.55f + 0.9f * broad.at(x, y) * fine.at(x, y)
                mix(px, at, DUST, haze * settle * cloud)
                val n = unit(seed xor 2, x, y)
                if (level >= 2 && n > 1f - specks * settle * 0.35f) mix(px, at, GRIME, 0.55f)
                else if (n < specks * settle) mix(px, at, SPECK, 0.45f + 0.4f * unit(seed xor 3, x, y))
            }
        }
        if (level >= 2) { // thick along the top edges and in the corners
            val edges = edgeDistance(face, 6)
            val rim = floatArrayOf(0f, 0f, 0.30f, 0.55f)[level]
            val clumps = Field(seed xor 11, w, h, 9f)
            for (y in 0 until h) {
                val up = (1f - y.toFloat() / h).pow(1.6f)
                for (x in 0 until w) {
                    val i = y * w + x
                    val d = edges[i]
                    if (d > 6) continue
                    mix(px, i * 4, DUST, rim * up * (7 - d) / 6f * (0.4f + 0.9f * clumps.at(x, y)))
                }
            }
        }
        val strands = intArrayOf(0, 2, 9, 18)[level]
        for (i in 0 until strands) {
            val x0 = unit(seed xor 4, i, 0) * w
            val y0 = unit(seed xor 4, i, 1) * h * 0.7f
            val angle = unit(seed xor 4, i, 2) * (2 * PI).toFloat()
            val len = 4f + unit(seed xor 4, i, 3) * (5f + 3f * level)
            val bend = (unit(seed xor 4, i, 4) - 0.5f) * 0.25f
            stroke(face, x0, y0, angle, bend, len, SPECK, 0.55f)
        }
    }

    // ------------------------------------------------------------------ wear
    private val RUB = rgb(232, 228, 218)

    private fun wear(face: Face, level: Int, seed: Long) {
        val w = face.w; val h = face.h; val px = face.rgba
        val edges = edgeDistance(face, 3)
        val rub = floatArrayOf(0f, 0.45f, 0.80f, 1f, 1f)[level]
        val reach = floatArrayOf(0f, 0.55f, 0.36f, 0.20f, 0.10f)[level]
        val patches = Field(seed, w, h, 22f); val scuffs = Field(seed xor 5, w, h, 30f)
        val cut = floatArrayOf(1f, 0.74f, 0.60f, 0.50f, 0.40f)[level]
        val scuffK = floatArrayOf(0f, 0.22f, 0.30f, 0.34f, 0.42f)[level]
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val at = i * 4
            if (px[at + 3] < 128) continue
            val d = edges[i]
            if (d <= 3) { // corners and edges rub pale where hands hold the cart
                val patchy = patches.at(x, y)
                if (patchy > reach) {
                    val edge = min((patchy - reach) / (1f - reach), 0.5f) * 2f
                    val cx = abs(x.toFloat() / w - 0.5f) * 2f; val cy = abs(y.toFloat() / h - 0.5f) * 2f
                    val corner = 0.35f + 0.65f * (cx * cy).pow(1.5f)
                    val near = (4 - d) / 3f
                    val grain = 0.75f + 0.25f * unit(seed xor 9, x, y)
                    mix(px, at, RUB, rub * near * grain * edge * corner)
                }
            }
            val scuff = scuffs.at(x, y)
            if (scuff > cut) {
                val grain = 0.7f + 0.3f * unit(seed xor 6, x, y)
                mix(px, at, RUB, (scuff - cut) / (1f - cut) * scuffK * grain)
            }
        }
        val scratches = intArrayOf(0, 4, 14, 30, 52)[level]
        val sk = floatArrayOf(0f, 0.30f, 0.38f, 0.45f, 0.52f)[level]
        for (i in 0 until scratches) {
            val x0 = unit(seed xor 7, i, 0) * w
            val y0 = unit(seed xor 7, i, 1) * h
            val angle = (unit(seed xor 7, i, 2) - 0.5f) * 1.2f + if (i % 3 == 0) 1.4f else 0f
            val len = 7f + unit(seed xor 7, i, 3) * 20f
            val bend = (unit(seed xor 7, i, 4) - 0.5f) * 0.06f
            stroke(face, x0, y0, angle, bend, len, RUB, 0.30f + sk * unit(seed xor 7, i, 5))
        }
    }

    private val PAPER_BACK = rgb(222, 216, 200)
    private val TORN_FIBRE = rgb(240, 236, 226)
    private val GLUE = rgb(150, 142, 120)

    /** Level 2 frays the label's edges; 3 tears a strip and dog-ears a corner; 4 ages it and takes two corners. */
    private fun wornLabel(face: Face, level: Int, seed: Long, label: IntArray) {
        if (level < 2) return
        val w = face.w; val h = face.h; val px = face.rgba
        val lx = min(label[0], w - 1); val ly = min(label[1], h - 1)
        val lw = min(label[2], w - lx); val lh = min(label[3], h - ly)
        val x1 = lx + lw; val y1 = ly + lh
        fun inside(x: Long, y: Long) = x >= lx && y >= ly && x < x1 && y < y1
        val shell = run {
            val sx = max(lx - 3, 0); val sy = ly + lh / 2
            val at = (sy * w + sx) * 4
            intArrayOf(px[at], px[at + 1], px[at + 2])
        }
        fun bare(x: Int, y: Int) {
            val at = (y * w + x) * 4
            px[at] = shell[0]; px[at + 1] = shell[1]; px[at + 2] = shell[2]
            mix(px, at, GLUE, 0.35f * unit(seed xor 31, (x / 2).toLong(), (y / 2).toLong()))
        }
        if (level >= 4) agedLabel(face, seed xor 38, intArrayOf(lx, ly, lw, lh))

        val fray = floatArrayOf(0f, 0f, 0.22f, 0.36f, 0.50f)[level]
        val patches = Field(seed xor 32, w, h, 16f); val ragged = Field(seed xor 37, w, h, 3f)
        for (y in ly until y1) for (x in lx until x1) {
            val d = minOf(x - lx, x1 - 1 - x, y - ly, y1 - 1 - y)
            val p = patches.at(x, y)
            val depth = ((p - (1f - fray)) / fray * 4f + ragged.at(x, y) * 1.5f).toInt().coerceAtLeast(0)
            if (p > 1f - fray && d <= min(depth, 4)) {
                val k = (0.85f - d * 0.12f) * (0.7f + 0.3f * unit(seed xor 33, x, y))
                mix(px, (y * w + x) * 4, TORN_FIBRE, k)
            }
        }
        if (level < 3) return

        // A strip torn from one edge: a ragged bite with white fibre at its rim.
        val side = remU(hash(seed xor 34, 0, 0), 4L).toInt()
        val along = (if (side < 2) lw else lh).toFloat()
        val start = along * (0.15f + 0.45f * unit(seed xor 34, 1, 0))
        val more = if (level >= 4) 1.5f else 1f
        val len = along * (0.18f + 0.14f * unit(seed xor 34, 2, 0)) * more
        val deep = min(lw, lh) * (0.06f + 0.05f * unit(seed xor 34, 3, 0)) * more
        for (y in ly until y1) for (x in lx until x1) {
            val into: Float; val pos: Float
            when (side) {
                0 -> { into = (y - ly).toFloat(); pos = (x - lx).toFloat() }
                1 -> { into = (y1 - 1 - y).toFloat(); pos = (x - lx).toFloat() }
                2 -> { into = (x - lx).toFloat(); pos = (y - ly).toFloat() }
                else -> { into = (x1 - 1 - x).toFloat(); pos = (y - ly).toFloat() }
            }
            val t = (pos - start) / len
            if (t < 0f || t > 1f) continue
            val rag = 0.55f + 0.45f * smooth(seed xor 35, pos, 0f, 3f)
            val bite = deep * sin(PI.toFloat() * t).pow(0.6f) * rag
            if (into < bite) bare(x, y)
            else if (into < bite + 1.6f) mix(px, (y * w + x) * 4, TORN_FIBRE, 0.85f)
        }

        // Dog-eared corner(s): past a fold line the label lies folded back over itself.
        val first = remU(hash(seed xor 36, 0, 0), 4L).toInt()
        val corners = if (level >= 4) intArrayOf(first, 3 - first) else intArrayOf(first)
        for ((k, corner) in corners.withIndex()) {
            val s = seed xor (k * 0x1d3L)
            val (cx, cy, sx, sy) = when (corner) {
                0 -> floatArrayOf(lx.toFloat(), ly.toFloat(), 1f, 1f)
                1 -> floatArrayOf(x1.toFloat(), ly.toFloat(), -1f, 1f)
                2 -> floatArrayOf(lx.toFloat(), y1.toFloat(), 1f, -1f)
                else -> floatArrayOf(x1.toFloat(), y1.toFloat(), -1f, -1f)
            }.let { Quad(it[0], it[1], it[2], it[3]) }
            val size = min(lw, lh) * (0.17f + 0.08f * unit(s xor 36, 1, 0))
            val skew = 0.75f + 0.5f * unit(s xor 36, 2, 0)
            val reachN = (size * 2.2f).toInt()
            val n = sqrt(skew * skew + 1f / (skew * skew))
            for (v in 0 until reachN) for (u in 0 until reachN) {
                val uf = u + 0.5f; val vf = v + 0.5f
                val xl = (cx + sx * uf).toLong(); val yl = (cy + sy * vf).toLong()
                if (!inside(xl, yl)) continue
                val x = xl.toInt(); val y = yl.toInt()
                val f = uf * skew + vf / skew
                if (f < size) { bare(x, y); continue }
                val past = f - size
                val back = past / n
                val at = (y * w + x) * 4
                if (back * n > size) {
                    val shade = (1f - (past - size) / 3f).coerceIn(0f, 1f) * 0.35f
                    if (shade > 0f) mix(px, at, BLACK, shade)
                    continue
                }
                val curl = 1f - back * n / size
                px[at] = PAPER_BACK[0]; px[at + 1] = PAPER_BACK[1]; px[at + 2] = PAPER_BACK[2]
                mix(px, at, WHITE, 0.25f * curl)
                mix(px, at, rgb(90, 84, 70), 0.18f * (1f - curl))
                if (abs(past) < 1f) mix(px, at, WHITE, 0.5f)
            }
        }
    }

    private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)

    private val YELLOWED = rgb(214, 196, 150)
    private val SMUDGE = rgb(70, 62, 50)

    private fun agedLabel(face: Face, seed: Long, l: IntArray) {
        val (lx, ly, lw, lh) = l.toList()
        val w = face.w; val h = face.h; val px = face.rgba
        val fade = Field(seed, w, h, 26f); val grain = Field(seed xor 1, w, h, 4f)
        for (y in ly until ly + lh) for (x in lx until lx + lw) {
            val at = (y * w + x) * 4
            if (px[at + 3] < 128) continue
            mix(px, at, YELLOWED, 0.16f + 0.30f * fade.at(x, y) + 0.06f * grain.at(x, y))
        }
        val size = min(lw, lh).toFloat()
        for (i in 0 until 2) { // thumb smudges near the label's sides
            val side = if (i == 0) 0.12f else 0.88f
            val cx = lx + lw * (side + (unit(seed xor 2, i, 0) - 0.5f) * 0.12f)
            val cy = ly + lh * (0.35f + 0.45f * unit(seed xor 2, i, 1))
            val rx = size * 0.14f; val ry = size * 0.19f
            val strength = 0.16f + 0.10f * unit(seed xor 2, i, 2)
            for (y in ly until ly + lh) for (x in lx until lx + lw) {
                val dx = (x - cx) / rx; val dy = (y - cy) / ry
                val r = sqrt(dx * dx + dy * dy) + 0.35f * (grain.at(x, y) - 0.5f)
                if (r < 1f) mix(px, (y * w + x) * 4, SMUDGE, strength * (1f - r).pow(0.7f))
            }
        }
    }

    private val STAIN = rgb(118, 88, 46)

    private fun stains(face: Face, seed: Long, label: IntArray?) {
        val w = face.w; val h = face.h; val px = face.rgba
        fun onLabel(x: Int, y: Int) = label != null && x >= label[0] && y >= label[1] && x < label[0] + label[2] && y < label[1] + label[3]
        val edge = Field(seed, w, h, 5f)
        val size = min(w, h).toFloat()
        val count = 2 + remU(hash(seed, 0, 0), 3L).toInt()
        for (i in 0 until count) {
            var centre: Pair<Float, Float>? = null
            for (t in 0 until 12) {
                val x = (unit(seed xor 1, i, t) * w).toInt(); val y = (unit(seed xor 2, i, t) * h).toInt()
                val at = (min(y, h - 1) * w + min(x, w - 1)) * 4
                if (px[at + 3] >= 128 && !onLabel(x, y)) { centre = x.toFloat() to y.toFloat(); break }
            }
            val (cx, cy) = centre ?: continue
            val r = size * (0.05f + 0.07f * unit(seed xor 3, i, 0))
            val squash = 0.7f + 0.5f * unit(seed xor 3, i, 1)
            val strength = 0.16f + 0.12f * unit(seed xor 3, i, 2)
            val reach = (r * 1.6f).toInt()
            for (dy in -reach..reach) for (dx in -reach..reach) {
                val x = cx.toInt() + dx; val y = cy.toInt() + dy
                if (x < 0 || y < 0 || x >= w || y >= h) continue
                val at = (y * w + x) * 4
                if (px[at + 3] < 128 || onLabel(x, y)) continue
                val d = sqrt((dx / squash).pow(2) + (dy * squash).pow(2)) / r + 0.45f * (edge.at(x, y) - 0.5f)
                if (d >= 1f) continue
                val ring = (1f - (1f - d) / 0.12f).coerceIn(0f, 1f)
                mix(px, at, STAIN, strength * (0.55f + 0.45f * d) + 0.22f * ring)
            }
        }
    }

    private fun insertEnd(face: Face, level: Int, seed: Long) {
        if (level < 2) return
        val w = face.w; val h = face.h; val px = face.rgba
        val bottom = (h - 1 downTo 0).firstOrNull { y -> (0 until w).any { x -> px[(y * w + x) * 4 + 3] >= 128 } } ?: (h - 1)
        val band = h * floatArrayOf(0f, 0f, 0.10f, 0.16f, 0.21f)[level]
        val strength = floatArrayOf(0f, 0f, 0.40f, 0.70f, 0.85f)[level]
        val haze = Field(seed xor 41, w, h, 10f)
        val top = max(bottom - band, 0f).toInt()
        for (y in top..bottom) {
            val near = (1f - (bottom - y) / max(band, 1f)).coerceIn(0f, 1f)
            for (x in 0 until w) {
                val at = (y * w + x) * 4
                if (px[at + 3] < 128) continue
                val grain = 0.6f + 0.4f * unit(seed xor 42, x, y)
                mix(px, at, RUB, strength * near.pow(1.4f) * (0.45f + 0.75f * haze.at(x, y)) * grain)
            }
        }
        val marks = intArrayOf(0, 0, 14, 34, 56)[level]
        for (i in 0 until marks) {
            val x0 = unit(seed xor 43, i, 0) * w
            val y0 = bottom - unit(seed xor 43, i, 1) * band * 0.7f
            val angle = (-PI / 2).toFloat() + (unit(seed xor 43, i, 2) - 0.5f) * 0.35f
            val len = 3f + unit(seed xor 43, i, 3) * band * 0.9f
            stroke(face, x0, y0, angle, 0f, len, RUB, 0.35f + 0.35f * unit(seed xor 43, i, 4))
        }
    }

    private fun stroke(face: Face, x0: Float, y0: Float, angle: Float, bend: Float, len: Float, colour: IntArray, strength: Float) {
        val steps = ceil(len * 2f).toInt()
        var x = x0; var y = y0; var a = angle
        for (s in 0 until steps) {
            val t = s.toFloat() / max(steps, 1)
            val taper = min(t * (1f - t) * 4f, 1f)
            val pxi = x.roundToInt(); val pyi = y.roundToInt()
            if (pxi >= 0 && pyi >= 0 && pxi < face.w && pyi < face.h) {
                val at = (pyi * face.w + pxi) * 4
                if (face.rgba[at + 3] >= 40) mix(face.rgba, at, colour, strength * taper)
            }
            x += cos(a) * 0.5f; y += sin(a) * 0.5f; a += bend * 0.5f
        }
    }

    // ------------------------------------------------------------------ shrink wrap
    private fun hull(face: Face): List<FloatArray> {
        val w = face.w; val h = face.h
        val pts = ArrayList<FloatArray>()
        for (y in 0 until h) {
            val l = (0 until w).firstOrNull { face.rgba[(y * w + it) * 4 + 3] >= 128 } ?: continue
            val r = (w - 1 downTo 0).firstOrNull { face.rgba[(y * w + it) * 4 + 3] >= 128 } ?: l
            pts += floatArrayOf(l.toFloat(), y.toFloat()); pts += floatArrayOf(r + 1f, y.toFloat())
            pts += floatArrayOf(l.toFloat(), y + 1f); pts += floatArrayOf(r + 1f, y + 1f)
        }
        val sorted = pts.sortedWith(compareBy<FloatArray>({ it[0] }, { it[1] }))
            .distinctBy { it[0] to it[1] }
        if (sorted.size < 3) return sorted
        fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val lower = ArrayList<FloatArray>()
        for (p in sorted) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0f) lower.removeAt(lower.size - 1); lower += p }
        val upper = ArrayList<FloatArray>()
        for (p in sorted.asReversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0f) upper.removeAt(upper.size - 1); upper += p }
        lower.removeAt(lower.size - 1); upper.removeAt(upper.size - 1)
        return lower + upper
    }

    private fun insideBy(poly: List<FloatArray>, x: Float, y: Float): Float = Edges(poly).insideBy(x, y)

    /** The hull's edges, worked out once: signed distance inside the hull (negative outside). */
    private class Edges(poly: List<FloatArray>) {
        val n = poly.size
        val ax = FloatArray(n); val ay = FloatArray(n); val ex = FloatArray(n); val ey = FloatArray(n); val len = FloatArray(n)
        init {
            for (i in 0 until n) {
                val a = poly[i]; val b = poly[(i + 1) % n]
                ax[i] = a[0]; ay[i] = a[1]; ex[i] = b[0] - a[0]; ey[i] = b[1] - a[1]
                len[i] = max(sqrt(ex[i] * ex[i] + ey[i] * ey[i]), 1e-3f)
            }
        }

        /** The distance; once it is below `floor` the exact value no longer matters and that is returned early. */
        fun insideBy(x: Float, y: Float, floor: Float = Float.NEGATIVE_INFINITY): Float {
            var best = Float.POSITIVE_INFINITY
            for (i in 0 until n) {
                best = min(best, (ex[i] * (y - ay[i]) - ey[i] * (x - ax[i])) / len[i])
                if (best < floor) return best
            }
            return best
        }
    }

    private val FILM = rgb(238, 243, 250)
    /** d = inside + slack - 1 + wave, with wave at most +1.2, is below -0.5 (skipped) whenever inside + slack < -0.7; a little margin. */
    private const val FAR_OUT = -0.75f

    /**
     * `alphaOnly`: only the coverage (alpha) the film leaves, which is all the price tag's
     * placement looks at; sheen, creases, the seal and the tag change colours only, so they are
     * skipped and the alpha comes out exactly as in a full wrap.
     */
    private fun wrap(face: Face, seed: Long, money: Money, text: TextCoverage?, solid: Int = SOLID, alphaOnly: Boolean = false) {
        val w = face.w; val h = face.h; val px = face.rgba
        shrink(face, FILM_SLACK, alphaOnly)
        val poly = hull(face)
        if (poly.size < 3) return
        val edges = Edges(poly)
        val slack = FILM_SLACK.toFloat()
        val slope = 0.55f
        val span = w + h * slope
        val bands = arrayOf(
            floatArrayOf(0.24f + 0.08f * unit(seed, 0, 0), 0.085f, 0.26f),
            floatArrayOf(0.64f + 0.08f * unit(seed, 1, 0), 0.05f, 0.18f),
        )
        fun sheen(fx: Float, fy: Float): Float {
            val along = (fx + fy * slope) / span
            if (bands.none { abs(along - it[0]) < it[1] + 0.02f }) return 0f
            val wobble = (smooth(seed xor 2, fx, fy, 30f) - 0.5f) * 0.03f
            var shine = 0f
            for (band in bands) {
                val centre = band[0]; val half = band[1]; val peak = band[2]
                val d = abs((along - centre + wobble) / half)
                if (d < 1f) {
                    val core = exp(-(d / 0.14f).pow(2))
                    shine = max(shine, peak * ((1f - d * d) + 0.5f * core))
                }
            }
            return shine
        }
        val cloud = 31
        for (y in 0 until h) for (x in 0 until w) {
            val at = (y * w + x) * 4
            val fx = x + 0.5f; val fy = y + 0.5f
            val a = px[at + 3]
            if (a == 255) {
                if (!alphaOnly) for (k in 0 until 3) px[at + k] = (px[at + k] * (256 - cloud) + FILM[k] * cloud) shr 8
            } else {
                // further out than this the pixel is skipped whatever the wave is
                val inside = edges.insideBy(fx, fy, FAR_OUT - slack)
                if (inside < FAR_OUT - slack) continue
                val wave = (smooth(seed xor 9, fx, fy, 16f) - 0.5f) * 2.4f
                val d = inside + slack - 1f + wave
                if (d < -0.5f) continue
                val edge = (1f - d / 2f).coerceIn(0f, 1f)
                val cover = (d + 0.5f).coerceIn(0f, 1f)
                val fa = (58f + 130f * edge) * cover / 255f
                val under = a / 255f
                val outA = fa + under * (1f - fa)
                if (outA <= 0f) continue
                if (!alphaOnly) for (k in 0 until 3) px[at + k] = ((FILM[k] * fa + px[at + k] * under * (1f - fa)) / outA).roundToInt().coerceIn(0, 255)
                px[at + 3] = (outA * 255f).roundToInt()
            }
            if (alphaOnly) continue
            val shine = sheen(fx, fy)
            if (shine > 0f) mix(px, at, WHITE, shine)
        }
        if (alphaOnly) return
        // Creases out of the pinched corners and in from the edges.
        val n = poly.size
        val corners = poly.indices.filter { i ->
            val p = poly[i]; val a = poly[(i + n - 1) % n]; val b = poly[(i + 1) % n]
            val ax = p[0] - a[0]; val ay = p[1] - a[1]; val bx = b[0] - p[0]; val by = b[1] - p[1]
            abs(ax * by - ay * bx) / max(sqrt(ax * ax + ay * ay) * sqrt(bx * bx + by * by), 1e-3f) > 0.5f
        }.map { poly[it] }
        fun crease(x: Float, y: Float, angle: Float, len: Float, k: Float) {
            val nx = -sin(angle); val ny = cos(angle)
            stroke(face, x + nx, y + ny, angle, 0f, len, BLACK, k * 0.3f)
            stroke(face, x, y, angle, 0f, len, WHITE, k)
        }
        var c = 0L
        for (p in corners) {
            val mid = atan2(h / 2f - p[1], w / 2f - p[0])
            for (k in 0 until 3) {
                c++
                val spread = (unit(seed xor 5, c, 0) - 0.5f) * 1.2f
                val len = 5f + unit(seed xor 5, c, 1) * 9f
                val start = 1f + k
                crease(p[0] + cos(mid) * start, p[1] + sin(mid) * start, mid + spread, len, 0.45f)
            }
        }
        repeat(26) {
            c++
            val t = unit(seed xor 6, c, 0)
            val i = min((t * n).toInt(), n - 1)
            val a = poly[i]; val b = poly[(i + 1) % n]
            val f = unit(seed xor 6, c, 1)
            val x0 = a[0] + (b[0] - a[0]) * f; val y0 = a[1] + (b[1] - a[1]) * f
            val inward = atan2(b[1] - a[1], b[0] - a[0]) + (PI / 2).toFloat()
            crease(x0, y0, inward + (unit(seed xor 6, c, 2) - 0.5f) * 1.2f, 3f + unit(seed xor 6, c, 3) * 6f, 0.4f)
        }
        // The heat seal along the top.
        val top = poly.minOf { it[1] } - slack + 1f
        val seam = top + 3f
        for (x in 0 until w) {
            val fx = x + 0.5f
            if (edges.insideBy(fx, seam) + slack < 4f) continue
            val wob = (smooth(seed xor 8, fx, 0f, 22f) - 0.5f) * 1.6f
            val crimp = if (x % 3 == 0) 0.55f else 0.25f
            for ((dy, colour, k) in listOf(Triple(0f, WHITE, crimp), Triple(1f, BLACK, 0.12f))) {
                val y = (seam + wob + dy).roundToInt()
                if (y < 0 || y >= h) continue
                val at = (y * w + x) * 4
                if (px[at + 3] > 0) mix(px, at, colour, k)
            }
        }
        if (text != null) priceSticker(face, seed, money, text, solid)
    }

    /** Scale the face down about its middle so `margin` pixels are left clear on its short sides. `alphaOnly`: colours not needed. */
    private fun shrink(face: Face, margin: Int, alphaOnly: Boolean = false) {
        val w = face.w; val h = face.h
        val short = min(w, h).toFloat()
        if (short <= 4f * margin) return
        val k = short / (short - 2f * margin)
        val cx = w / 2f; val cy = h / 2f
        val src = face.rgba.copyOf()
        val dst = face.rgba
        fun mapI(n: Int, c: Float, whole: IntArray, frac: IntArray) {
            for (i in 0 until n) {
                val s = (i + 0.5f - c) * k + c - 0.5f
                val f = floor(s)
                whole[i] = f.toInt(); frac[i] = ((s - f) * 256f).toInt()
            }
        }
        val xs = IntArray(w); val txs = IntArray(w); mapI(w, cx, xs, txs)
        val ys = IntArray(h); val tys = IntArray(h); mapI(h, cy, ys, tys)
        // the four texels' offsets (-1 = off the face) and weights
        val off = IntArray(4); val wg = LongArray(4)
        for (y in 0 until h) {
            val y0 = ys[y]; val ty = tys[y]
            for (x in 0 until w) {
                val x0 = xs[x]; val tx = txs[x]
                off[0] = texelAt(x0, y0, w, h); off[1] = texelAt(x0 + 1, y0, w, h)
                off[2] = texelAt(x0, y0 + 1, w, h); off[3] = texelAt(x0 + 1, y0 + 1, w, h)
                wg[0] = ((256 - tx) * (256 - ty)).toLong(); wg[1] = (tx * (256 - ty)).toLong()
                wg[2] = ((256 - tx) * ty).toLong(); wg[3] = (tx * ty).toLong()
                val at = (y * w + x) * 4
                var allSolid = true
                for (t in 0 until 4) if (off[t] < 0 || src[off[t] + 3] != 255) { allSolid = false; break }
                if (allSolid) {
                    if (!alphaOnly) for (c in 0 until 3) {
                        var sum = 0L
                        for (t in 0 until 4) sum += src[off[t] + c] * wg[t]
                        dst[at + c] = ((sum + (1L shl 15)) shr 16).toInt()
                    }
                    dst[at + 3] = 255
                    continue
                }
                var alpha = 0L
                for (t in 0 until 4) if (off[t] >= 0) alpha += src[off[t] + 3] * wg[t]
                if (alpha < (1L shl 15)) { for (c in 0 until 4) dst[at + c] = 0; continue }
                if (!alphaOnly) for (c in 0 until 3) {
                    var sum = 0L
                    for (t in 0 until 4) if (off[t] >= 0) sum += src[off[t] + c].toLong() * src[off[t] + 3] * wg[t]
                    dst[at + c] = min((sum + alpha / 2) / alpha, 255L).toInt()
                }
                dst[at + 3] = min((alpha + (1L shl 15)) shr 16, 255L).toInt()
            }
        }
    }

    private fun texelAt(x: Int, y: Int, w: Int, h: Int) = if (x < 0 || y < 0 || x >= w || y >= h) -1 else (y * w + x) * 4

    // ------------------------------------------------------------------ price sticker
    private val STAMP_INK = rgb(52, 44, 92)
    private val TAG_WHITE = rgb(232, 230, 224)
    private val TAG_YELLOW = rgb(226, 200, 52)
    private val TAG_RED = rgb(206, 44, 40)

    private class Tag(val w: Int, val h: Int, colour: IntArray, val seed: Long, shape: (Float, Float) -> Boolean) {
        val rgba = IntArray(w * h * 4)
        init {
            for (y in 0 until h) for (x in 0 until w) {
                if (!shape(x + 0.5f, y + 0.5f)) continue
                val at = (y * w + x) * 4
                val grain = 0.93f + 0.07f * unit(seed xor 21, x, y)
                val scuff = 1f - 0.10f * smooth(seed xor 22, x.toFloat(), y.toFloat(), 7f)
                for (k in 0 until 3) rgba[at + k] = (colour[k] * grain * scuff).toInt()
                rgba[at + 3] = 255
            }
        }

        fun print(text: TextCoverage, x: Int, y: Int, bw: Int, bh: Int, words: String, px: Float, ink: IntArray, stamped: Boolean) {
            val cov = text(bw, bh, words, px)
            for (by in 0 until bh) for (bx in 0 until bw) {
                val a = cov[by * bw + bx]
                val tx = x + bx; val ty = y + by
                if (a == 0 || tx >= w || ty >= h) continue
                val at = (ty * w + tx) * 4
                if (rgba[at + 3] == 0) continue
                var k = a / 255f
                if (stamped) {
                    val patchy = smooth(seed xor 23, tx.toFloat(), ty.toFloat(), 5f)
                    val speck = unit(seed xor 24, tx, ty)
                    k *= min(0.55f + 0.75f * patchy, 1f) * if (speck < 0.12f) 0.35f else 0.9f
                }
                mix(rgba, at, ink, k)
            }
        }

        fun rule(x0: Int, x1: Int, y: Int, ink: IntArray, k: Float) {
            for (x in x0 until min(x1, w)) if (y < h) {
                val at = (y * w + x) * 4
                if (rgba[at + 3] > 0) mix(rgba, at, ink, k)
            }
        }
    }

    private fun notched(w: Float, h: Float): (Float, Float) -> Boolean = { x, y ->
        fun notch(cy: Float) = sqrt((x - w / 2).pow(2) + (y - cy).pow(2)) < 4f
        x > 0.5f && y > 0.5f && x < w - 0.5f && y < h - 0.5f && !notch(0f) && !notch(h)
    }

    private fun scalloped(w: Float, h: Float): (Float, Float) -> Boolean = { x, y ->
        fun bite(cx: Float, cy: Float) = sqrt((x - cx).pow(2) + (y - cy).pow(2)) < h * 0.2f
        val e = 9f
        fun bulge(cx: Float) = (x - cx).pow(2) / (e * e) + (y - h / 2).pow(2) / (h * h * 0.09f) <= 1f
        val body = x > e && x < w - e && y > 0.5f && y < h - 0.5f
        (body && !bite(e, 0f) && !bite(e, h) && !bite(w - e, 0f) && !bite(w - e, h)) || bulge(e) || bulge(w - e)
    }

    private fun priceSticker(face: Face, seed: Long, money: Money, text: TextCoverage, solid: Int = SOLID) {
        fun pick(n: Long, of: Int) = remU(hash(seed xor 0x9a1c, n, 0), of.toLong()).toInt()
        val prices = money.prices()
        val price = prices[pick(1, prices.size)]
        fun z(v: Float) = (v * 1.3f).roundToLong().toInt()
        fun zf(v: Float) = v * 1.3f
        val dark = rgb(30, 28, 20)
        val tag = when (pick(0, 4)) {
            0 -> { // marked down
                val was = 3 + pick(1, prices.size - 3)
                val now = pick(2, was)
                val w = z(62f); val h = z(44f)
                Tag(w, h, TAG_YELLOW, seed) { x, y -> x > 0.5f && y > 0.5f && x < w - 0.5f && y < h - 0.5f }.apply {
                    print(text, z(2f), z(2f), z(26f), z(7f), "ORIGINAL", zf(5.5f), dark, false)
                    print(text, z(2f), z(8f), z(17f), z(7f), "PRICE", zf(5.5f), dark, false)
                    print(text, z(27f), z(3f), z(34f), z(12f), money.show(prices[was]), zf(9f), STAMP_INK, true)
                    rule(z(29f), z(60f), z(9f), dark, 0.85f)
                    print(text, 0, z(16f), w, z(10f), "DISCOUNTED", zf(8.5f), dark, false)
                    print(text, 0, z(25f), w, z(18f), money.show(prices[now]), zf(15f), STAMP_INK, true)
                }
            }
            1 -> { // price gun label with red rules
                val w = z(66f); val h = z(30f)
                Tag(w, h, TAG_WHITE, seed, notched(w.toFloat(), h.toFloat())).apply {
                    rule(z(3f), w - z(3f), z(5f), TAG_RED, 0.85f)
                    rule(z(3f), w - z(3f), h - z(5f), TAG_RED, 0.85f)
                    print(text, 0, z(7f), w, z(17f), money.show(price), zf(14f), STAMP_INK, true)
                }
            }
            2 -> { // scalloped: stock number over the price
                val code = 10_000_000L + remU(hash(seed xor 0x51c, 3, 0), 89_999_999L)
                val w = z(72f); val h = z(34f)
                Tag(w, h, TAG_WHITE, seed, scalloped(w.toFloat(), h.toFloat())).apply {
                    print(text, z(4f), z(3f), w - z(8f), z(10f), "B  $code", zf(7.5f), STAMP_INK, true)
                    print(text, z(4f), z(13f), w - z(8f), z(18f), money.showSpaced(price), zf(14f), STAMP_INK, true)
                }
            }
            else -> { // the shop's own label
                val w = z(64f); val h = z(30f)
                Tag(w, h, TAG_WHITE, seed, notched(w.toFloat(), h.toFloat())).apply {
                    print(text, z(14f), z(2f), z(48f), z(10f), "Dis Shop", zf(8f), TAG_RED, false)
                    print(text, 0, z(11f), w, z(17f), money.show(price), zf(13f), rgb(120, 124, 132), true)
                }
            }
        }
        val (x0, y0) = pricePlace(face, seed, tag.w, tag.h, solid)
        val tilt = (unit(seed xor 0x711, 8, 8) - 0.5f) * 0.28f
        paste(face, tag, max(x0, 0), max(y0, 0), tilt)
    }

    /** Size of the price tag this seed picks (before tilt). */
    private fun priceSize(seed: Long): IntArray {
        val kind = remU(hash(seed xor 0x9a1c, 0, 0), 4L).toInt()
        fun z(v: Float) = (v * 1.3f).roundToLong().toInt()
        return when (kind) { 0 -> intArrayOf(z(62f), z(44f)); 1 -> intArrayOf(z(66f), z(30f)); 2 -> intArrayOf(z(72f), z(34f)); else -> intArrayOf(z(64f), z(30f)) }
    }

    /** Where the price tag goes: Fragile's corner first; a round face (a disc) has no corners, so
     *  step toward the middle until the whole tag sits on the item. */
    private fun pricePlace(face: Face, seed: Long, tw: Int, th: Int, solid: Int = SOLID): Pair<Int, Int> {
        fun pick(n: Long, of: Int) = remU(hash(seed xor 0x9a1c, n, 0), of.toLong()).toInt()
        val w = face.w; val h = face.h
        val inset = FILM_SLACK + 6 + pick(5, 8)
        val right = pick(6, 3) != 0
        val low = pick(7, 4) == 0
        val fx0 = if (right) w - tw - inset else inset
        val fy0 = if (low) h - th - inset else inset
        val cx = (w - tw) / 2f; val cy = (h - th) / 2f
        for (step in 0..10) {
            val t = step / 10f * 0.8f
            val x = (fx0 + (cx - fx0) * t).roundToInt(); val y = (fy0 + (cy - fy0) * t).roundToInt()
            if (supported(face, x, y, tw, th, solid)) return max(x, 0) to max(y, 0)
        }
        return max(fx0, 0) to max(fy0, 0)
    }

    /** The price tag's box [x, y, w, h] on a face that will be wrapped with this (salted) seed:
     *  worked out on a copy wrapped the same way (case and film), where the tag will really go. */
    fun priceRect(face: Face, wrapSeed: Long, jewel: Boolean = false): IntArray {
        val f = Face(face.w, face.h, face.rgba.copyOf())
        if (jewel) jewelCase(f)
        val solid = if (jewel) JEWEL_SOLID else SOLID
        wrap(f, wrapSeed, Money.DOLLAR, null, solid, alphaOnly = true)
        val (tw, th) = priceSize(wrapSeed).let { it[0] to it[1] }
        val (x, y) = pricePlace(f, wrapSeed, tw, th, solid)
        return intArrayOf(x, y, tw, th)
    }

    // ------------------------------------------------------------------ jewel case
    /** A jewel case is this much wider/taller than the disc in it (142 x 125 mm round a 120 mm disc, near enough). */
    const val JEWEL_W = 1.18f
    const val JEWEL_H = 1.06f
    /** Price tags may sit on the case's clear plastic (case + film is about this opaque). */
    private const val JEWEL_SOLID = 90
    private const val SOLID = 200

    /** The disc in the middle of a bigger, empty canvas the size of its jewel case. */
    fun caseCanvas(disc: Face): Face {
        val w = (disc.w * JEWEL_W).roundToInt(); val h = (disc.h * JEWEL_H).roundToInt()
        val ox = (w - disc.w) / 2; val oy = (h - disc.h) / 2
        val out = IntArray(w * h * 4)
        for (y in 0 until disc.h) disc.rgba.copyInto(out, ((y + oy) * w + ox) * 4, y * disc.w * 4, y * disc.w * 4 + disc.w * 4)
        return Face(w, h, out)
    }

    /** Lay `a` of colour `c` over the pixel (straight alpha). */
    private fun over(px: IntArray, at: Int, c: IntArray, a: Float) {
        val under = px[at + 3] / 255f
        val outA = a + under * (1f - a)
        if (outA <= 0f) return
        for (k in 0 until 3) px[at + k] = ((c[k] * a + px[at + k] * under * (1f - a)) / outA).roundToInt().coerceIn(0, 255)
        px[at + 3] = (outA * 255f).roundToInt()
    }

    /**
     * A clear CD jewel case drawn over a disc on its [caseCanvas]: smoky hinge with ridges on the
     * left, bright moulded rim, a faint frame line, a hazy clear front with a broad reflection,
     * and the tray's toothed hub showing through the disc's centre hole.
     */
    fun jewelCase(face: Face) {
        val w = face.w; val h = face.h; val px = face.rgba
        val x0 = 0.5f; val y0 = 0.5f; val x1 = w - 0.5f; val y1 = h - 0.5f
        val corner = 3f
        val hinge = w * 0.075f
        val cx = w / 2f; val cy = h / 2f
        val discR = h / JEWEL_H / 2f
        // the centre hole, as the picture has it
        var holeR = 0f
        // (a 15 mm hole: 0.125 of a 120 mm disc's radius, 0.19 of an 80 mm one; some pictures leave
        // more of the middle clear, so stop there)
        while (holeR < discR * 0.2f) {
            val at = (cy.toInt() * w + (cx + holeR).toInt().coerceAtMost(w - 1)) * 4
            if (px[at + 3] >= 128) break
            holeR += 1f
        }
        val light = rgb(238, 242, 247); val line = rgb(112, 118, 128)
        val smoke = rgb(52, 55, 62); val ridge = rgb(118, 122, 132)
        val clear = rgb(214, 224, 236)
        for (y in 0 until h) for (x in 0 until w) {
            val fx = x + 0.5f; val fy = y + 0.5f
            // rounded corners
            val qx = max(max(x0 + corner - fx, fx - (x1 - corner)), 0f); val qy = max(max(y0 + corner - fy, fy - (y1 - corner)), 0f)
            if (qx * qx + qy * qy > corner * corner) continue
            val at = (y * w + x) * 4
            val e = min(min(fx - x0, x1 - fx), min(fy - y0, y1 - fy))
            val d = sqrt((fx - cx).pow(2) + (fy - cy).pow(2))
            when {
                e < 1.6f -> over(px, at, light, 0.92f)
                e < 2.6f -> over(px, at, line, 0.6f)
                fx < x0 + hinge -> {
                    val r = ((fx - x0).toInt() % 3 == 0)
                    val knuckle = fy < y0 + h * 0.09f || fy > y1 - h * 0.09f
                    over(px, at, if (r) ridge else smoke, if (knuckle) 0.9f else 0.78f)
                }
                abs(fx - (x0 + hinge)) < 1.2f -> over(px, at, light, 0.7f)
                else -> {
                    // the clear front: a light haze, a little stronger toward the top, and its frame line
                    over(px, at, clear, 0.16f + 0.08f * (1f - fy / h))
                    if (abs(e - 6f) < 0.7f) over(px, at, light, 0.45f)
                    // the tray hub through the hole: a ring of teeth
                    if (holeR > 3f && d < holeR && d > holeR * 0.5f) {
                        val ang = atan2(fy - cy, fx - cx)
                        if (cos(ang * 12f) > 0.1f) over(px, at, light, 0.7f) else over(px, at, line, 0.45f)
                    }
                }
            }
            // a broad reflection across the front
            val band = (fx - fy * 0.45f - w * 0.28f) / (w * 0.07f)
            val shine = exp(-band * band) * 0.16f
            if (shine > 0.01f && px[at + 3] > 0) mix(px, at, WHITE, shine)
        }
    }

    // ------------------------------------------------------------------ favourite heart
    private val HEART_RED = rgb(214, 36, 52)

    /** Inside the heart curve (x^2 + y^2 - 1)^3 - x^2 y^3 <= 0, for u, v in -1.3..1.3 (v up). */
    private fun inHeart(u: Float, v: Float, grow: Float = 0f): Boolean {
        val x = u / (1f + grow); val y = v / (1f + grow)
        val a = x * x + y * y - 1f
        return a * a * a - x * x * y * y * y <= 0f
    }

    /**
     * A die-cut vinyl heart: red with a white border and a glossy highlight, pasted with a slight
     * tilt. Goes in a corner of the shell that is solid, off the label if it can, and clear of the
     * price tag (`avoid`, [x, y, w, h]) so the two never overlap.
     */
    fun heartSticker(face: Face, seed: Long, label: IntArray?, avoid: IntArray?) {
        val size = (min(face.w, face.h) * 0.24f).roundToInt().coerceIn(24, 72)
        val sw = size; val sh = size
        val border = max(2f, size * 0.07f) / (size / 2.6f) // in heart units
        val tag = Tag(sw, sh, TAG_WHITE, seed xor 0x4ea7) { x, y ->
            inHeart((x / sw - 0.5f) * 2.6f, -((y / sh - 0.52f) * 2.6f), border)
        }
        val px = tag.rgba
        for (y in 0 until sh) for (x in 0 until sw) {
            val u = (x + 0.5f) / sw - 0.5f; val v = (y + 0.5f) / sh - 0.52f
            if (!inHeart(u * 2.6f, -v * 2.6f)) continue
            val at = (y * sw + x) * 4
            // red, a little darker toward the point, a soft gloss up and to the left
            val shade = 1f - 0.22f * (v + 0.5f).coerceIn(0f, 1f)
            val grain = 0.95f + 0.05f * unit(seed xor 0x4ea8, x, y)
            for (k in 0 until 3) px[at + k] = (HEART_RED[k] * shade * grain).toInt().coerceIn(0, 255)
            val gx = u + 0.2f; val gy = v + 0.2f
            val gloss = exp(-(gx * gx + gy * gy * 2.2f) / 0.012f)
            if (gloss > 0.02f) mix(px, at, TAG_WHITE, min(gloss * 0.75f, 0.75f))
        }

        val w = face.w; val h = face.h
        val inset = FILM_SLACK + 4
        fun overlaps(x: Int, y: Int, r: IntArray?, pad: Int) = r != null &&
            x < r[0] + r[2] + pad && x + sw + pad > r[0] && y < r[1] + r[3] + pad && y + sh + pad > r[1]
        // nearest the seed's corner first: a grid of spots, ordered by distance from that corner
        val corners = listOf(inset to inset, w - sw - inset to inset, inset to h - sh - inset, w - sw - inset to h - sh - inset)
        val (kx, ky) = corners[remU(hash(seed xor 0x4ea9, 1, 0), 4L).toInt()]
        val step = max(2, sw / 8)
        val spots = ArrayList<Pair<Int, Int>>()
        var gy = inset
        while (gy <= h - sh - inset) { var gx = inset; while (gx <= w - sw - inset) { spots += gx to gy; gx += step }; gy += step }
        // Score each spot that is on the item and clear of the price tag: plain plastic beats busy
        // label art (labels of scraped cart photos are not known, so we look at the picture), a
        // known label costs a lot, and nearer the seed's corner wins ties.
        val diag = sqrt((w * w + h * h).toFloat())
        fun busy(x0: Int, y0: Int): Float {
            var sum = 0f; var sq = 0f; val n = 7
            for (j in 0 until n) for (i in 0 until n) {
                val at = ((y0 + sh * j / (n - 1)).coerceAtMost(h - 1) * w + (x0 + sw * i / (n - 1)).coerceAtMost(w - 1)) * 4
                val l = 0.3f * face.rgba[at] + 0.59f * face.rgba[at + 1] + 0.11f * face.rgba[at + 2]
                sum += l; sq += l * l
            }
            val m = sum / (n * n)
            return sqrt(max(0f, sq / (n * n) - m * m))
        }
        val pick = spots.filter { (x, y) -> supported(face, x, y, sw, sh) && !overlaps(x, y, avoid, 12) }
            .minByOrNull { (x, y) ->
                val d = sqrt(((x - kx) * (x - kx) + (y - ky) * (y - ky)).toFloat()) / diag
                (if (overlaps(x, y, label, 0)) 1000f else 0f) + busy(x, y) + 25f * d
            } ?: return
        val tilt = (unit(seed xor 0x4eaa, 3, 3) - 0.5f) * 0.5f
        paste(face, tag, pick.first, pick.second, tilt)
    }

    /** Whether a w x h rectangle at (x, y) lies on solid parts of the face (sampled on a 5 x 4 grid, with a margin for tilt). */
    private fun supported(face: Face, x: Int, y: Int, w: Int, h: Int, solid: Int = SOLID): Boolean {
        val m = 4
        for (j in 0..3) for (i in 0..4) {
            val px = x - m + (w + 2 * m) * i / 4; val py = y - m + (h + 2 * m) * j / 3
            if (px < 0 || py < 0 || px >= face.w || py >= face.h) return false
            if (face.rgba[(py * face.w + px) * 4 + 3] < solid) return false
        }
        return true
    }

    private fun paste(back: Face, tag: Tag, x0: Int, y0: Int, tilt: Float) {
        val sw = tag.w; val sh = tag.h; val paper = tag.rgba
        val cx = sw / 2f; val cy = sh / 2f
        val s = sin(tilt); val c = cos(tilt)
        val pad = ceil(max(sw, sh) * abs(sin(tilt))).toInt() + 3
        fun on(px: Int, py: Int) = px >= 0 && py >= 0 && px < sw && py < sh && paper[(py * sw + px) * 4 + 3] > 0
        for (y in -pad until sh + pad) for (x in -pad until sw + pad) {
            val dx = x + 0.5f - cx; val dy = y + 0.5f - cy
            val u = dx * c + dy * s + cx; val v = -dx * s + dy * c + cy
            val bx = x0 + x; val by = y0 + y
            if (bx < 0 || by < 0 || bx >= back.w || by >= back.h) continue
            val at = (by * back.w + bx) * 4
            if (back.rgba[at + 3] == 0) continue
            val ui = floor(u).toInt(); val vi = floor(v).toInt()
            if (on(ui, vi)) {
                val si = (vi * sw + ui) * 4
                back.rgba[at] = paper[si]; back.rgba[at + 1] = paper[si + 1]; back.rgba[at + 2] = paper[si + 2]
                back.rgba[at + 3] = 255
            } else if (on(ui, vi - 1)) mix(back.rgba, at, BLACK, 0.35f)
        }
    }
    // ------------------------------------------------------------------ film tear-off (film_of)
    /**
     * The shrink wrap alone, as a layer to draw over the bare cart while it is torn off. Found
     * as Fragile does: wrap the outline twice, painted black and white; where the two differ the
     * cart shows through, what they share is the film, price sticker included.
     */
    fun filmOf(face: Face, seed: Long, money: Money, text: TextCoverage? = null, jewel: Boolean = false): Face {
        fun painted(v: Int): Face {
            val f = Face(face.w, face.h, face.rgba.copyOf())
            for (i in 0 until f.w * f.h) { f.rgba[i * 4] = v; f.rgba[i * 4 + 1] = v; f.rgba[i * 4 + 2] = v }
            // the case is packaging too: it comes away with the film
            if (jewel) jewelCase(f)
            wrap(f, seed xor WRAP_SALT, money, text, if (jewel) JEWEL_SOLID else SOLID)
            return f
        }
        val film = painted(0); val light = painted(255)
        for (i in 0 until film.w * film.h) {
            val at = i * 4
            val all = film.rgba[at + 3]
            if (all == 0) continue
            val through = (light.rgba[at + 1] - min(film.rgba[at + 1], light.rgba[at + 1])) * all / 255
            val alpha = (all - through).coerceAtLeast(0)
            if (alpha == 0) { for (c in 0 until 4) film.rgba[at + c] = 0; continue }
            for (c in 0 until 3) film.rgba[at + c] = min(film.rgba[at + c] * all / alpha, 255)
            film.rgba[at + 3] = alpha
        }
        return film
    }

    // ------------------------------------------------------------------ play-time sticker
    const val STICKER_W = 76
    const val STICKER_H = 26
    private const val ICON_ROOM = 12
    private val STICKER_PAPER = rgb(244, 240, 226)
    private val STICKER_INK = rgb(38, 44, 80)

    /** Where the sticker goes on each board (Fragile's sticker_at), by shell kind. */
    fun stickerSpot(kind: String, w: Int, h: Int): IntArray? {
        val spot = when (kind) {
            "gba" -> intArrayOf(224, 56)
            "nds" -> intArrayOf(40, 174)
            "n64" -> intArrayOf(142, 50)
            "n3ds" -> intArrayOf(32, 214)
            "vita" -> intArrayOf(28, 270)
            "switch" -> intArrayOf(30, 34)
            "nes" -> intArrayOf(114, 100)
            "snes" -> intArrayOf(116, 31)
            "disc" -> intArrayOf(130, 82)
            "gb", "gbc" -> intArrayOf(28, 14)
            else -> return null
        }
        return spot.takeIf { it[0] + STICKER_W <= w && it[1] + STICKER_H <= h }
    }

    /**
     * A small paper sticker with the time played written on it by hand, and a printed stopwatch
     * in its corner. `hand(w, h)` returns the writing's coverage for a w x h box.
     */
    fun playSticker(back: Face, at: IntArray, seed: Long, hand: (Int, Int) -> IntArray) {
        val sw = STICKER_W; val sh = STICKER_H
        val s = seed // which = 0 for the play-time sticker
        val tilt = (unit(s, 8, 8) - 0.5f) * 0.06f
        val paper = IntArray(sw * sh * 4)
        for (y in 0 until sh) for (x in 0 until sw) {
            val r = 3f
            val fx = x + 0.5f; val fy = y + 0.5f
            val cx = fx.coerceIn(r, sw - r); val cy = fy.coerceIn(r, sh - r)
            if ((fx - cx).pow(2) + (fy - cy).pow(2) > r * r) continue
            val i = (y * sw + x) * 4
            val grain = 0.96f + 0.04f * unit(s xor 11, x, y)
            for (k in 0 until 3) paper[i + k] = (STICKER_PAPER[k] * grain).toInt()
            paper[i + 3] = 255
        }
        val room = sw - ICON_ROOM
        val cov = hand(room, sh)
        for (i in 0 until room * sh) {
            val a = cov.getOrElse(i) { 0 }
            val at2 = ((i / room) * sw + i % room) * 4
            if (a == 0 || paper[at2 + 3] == 0) continue
            mix(paper, at2, STICKER_INK, a / 255f)
        }
        drawStopwatch(paper, sw, STICKER_INK)
        val tag = Tag(sw, sh, STICKER_PAPER, s) { _, _ -> false }
        paper.copyInto(tag.rgba, 0, 0, paper.size)
        paste(back, tag, at[0], at[1], tilt)
    }

    private fun drawStopwatch(paper: IntArray, sw: Int, ink: IntArray) {
        val size = 10; val samples = 4
        val x0 = sw - size - 3; val y0 = 3
        fun inBox(x: Float, y: Float, a: Float, b: Float, c: Float, d: Float) = x in a..c && y in b..d
        fun inked(x: Float, y: Float): Boolean {
            val dd = sqrt((x - 5f).pow(2) + (y - 5.9f).pow(2))
            return dd in 3f..4f || inBox(x, y, 4.1f, 0.3f, 5.9f, 1.9f) || inBox(x, y, 4.6f, 1.4f, 5.4f, 2.2f) ||
                inBox(x, y, 7.6f, 1.6f, 8.6f, 2.6f) || inBox(x, y, 4.6f, 3.4f, 5.4f, 6.2f) || inBox(x, y, 4.6f, 5.4f, 6.8f, 6.2f)
        }
        for (py in 0 until size) for (px in 0 until size) {
            var hits = 0
            for (sy in 0 until samples) for (sx in 0 until samples)
                if (inked(px + (sx + 0.5f) / samples, py + (sy + 0.5f) / samples)) hits++
            val at = ((y0 + py) * sw + x0 + px) * 4
            if (hits == 0 || paper[at + 3] == 0) continue
            mix(paper, at, ink, hits.toFloat() / (samples * samples) * 0.9f)
        }
    }

    /** Fragile's clean_label: drop (...) and [...] groups and lone dashes. */
    fun cleanLabel(stem: String): String {
        val bare = StringBuilder(); var depth = 0
        for (ch in stem) when (ch) {
            '(', '[' -> depth++
            ')', ']' -> depth = max(0, depth - 1)
            else -> if (depth == 0) bare.append(ch)
        }
        val out = bare.split(Regex("\\s+")).filter { it.isNotEmpty() && it != "-" }.joinToString(" ")
        return out.ifEmpty { stem }
    }

    /** The ROM chip's printing: the title in capitals, up to 3 lines of about 10 characters. */
    fun romMarking(stem: String): List<String> {
        val title = ArrayList<String>()
        for (word in cleanLabel(stem).uppercase().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val last = title.lastOrNull()
            if (last != null && last.length + 1 + word.length <= 10) title[title.size - 1] = "$last $word" else title += word
        }
        if (title.size > 3) {
            val tail = title.subList(2, title.size).joinToString(" ")
            while (title.size > 2) title.removeAt(title.size - 1)
            title += tail
        }
        return title
    }

}

/** Long.remainderUnsigned, in common Kotlin. */
private fun remU(x: Long, n: Long): Long = (x.toULong() % n.toULong()).toLong()
