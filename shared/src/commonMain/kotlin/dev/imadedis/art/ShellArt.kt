package dev.imadedis.art

import dev.imadedis.image.Image
import dev.imadedis.image.Scale
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.library.CartColours
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the platform's art comes from: asset pictures by name ("shells/gb_neutral.png",
 * "boards/board.png"; the platform decides which art set and how to decode), and scaling
 * (Android keeps its own so its carts stay as they were; others use [Scale]).
 */
interface ArtAssets {
    fun image(name: String): Image?
    fun scale(src: Image, w: Int, h: Int): Image = Scale.to(src, w, h)
}

/**
 * Port of slot-es-de tools/slotshells.py: shell table and cart/disc compositing, in common
 * Kotlin for every platform (Android wraps it as Shells).
 *
 * Pixel maths follows the numpy version (float maths, truncating casts, unpremultiplied
 * RGB so transparent pixels keep their stored colour). Known differences: no Lanczos, so
 * resizing is stepwise halving plus bilinear; the disc edge uses a true Gaussian (sigma 0.8)
 * where Pillow uses box-blur passes.
 */
object ShellArt {
    data class Rect(val x: Int, val y: Int, val w: Int, val h: Int)
    data class Shell(val png: String, val label: Rect?, val base: Int)

    val SHELLS = mapOf(
        "gb" to Shell("gb_neutral.png", Rect(44, 95, 223, 199), rgb(0x9a, 0x97, 0x8f)),
        "gbc" to Shell("gbc_neutral.png", Rect(45, 110, 223, 199), rgb(0x7a, 0x66, 0xb0)),
        "gba" to Shell("gba_neutral.png", Rect(48, 50, 264, 136), rgb(0x5a, 0x4f, 0xb5)),
        "nes" to Shell("nes_neutral.png", Rect(122, 2, 143, 232), rgb(0x8a, 0x8a, 0x8e)),
        "snes" to Shell("snes_neutral.png", Rect(68, 2, 223, 99), rgb(0x9a, 0x99, 0xa0)),
        "nds" to Shell("nds_neutral.png", Rect(30, 20, 244, 261), rgb(0x32, 0x32, 0x36)),
        "n3ds" to Shell("n3ds_neutral.png", Rect(30, 20, 244, 261), rgb(0xd6, 0xd6, 0xda)),
        "vita" to Shell("vita_neutral.png", Rect(16, 38, 208, 236), rgb(0x2c, 0x2c, 0x32)),
        "switch" to Shell("switch_neutral.png", Rect(18, 18, 204, 236), rgb(0x3a, 0x3a, 0x40)),
        "n64" to Shell("n64_neutral.png", Rect(48, 18, 264, 140), rgb(0x6a, 0x6a, 0x70)),
        "disc" to Shell("disc_neutral.png", null, rgb(0xd8, 0xd8, 0xdc)),
        "generic" to Shell("generic_neutral.png", Rect(40, 60, 220, 150), rgb(0x44, 0x44, 0x4a)),
    )

    /** ES-DE system short name -> (shell kind, tint override or null). */
    val SYSTEMS: Map<String, Pair<String, Int?>> = mapOf(
        "gb" to ("gb" to null), "gbc" to ("gbc" to null), "gba" to ("gba" to null), "nds" to ("nds" to null),
        "gameandwatch" to ("generic" to rgb(0x9a, 0x9a, 0x9a)),
        "nes" to ("nes" to null), "famicom" to ("nes" to null), "snes" to ("snes" to null), "sfc" to ("snes" to null),
        "n64" to ("n64" to null),
        "gc" to ("disc" to rgb(0x8a, 0x80, 0xc8)),
        "wii" to ("disc" to rgb(0xe8, 0xe8, 0xec)),
        "wiiu" to ("disc" to rgb(0x70, 0xc0, 0xe0)),
        "switch" to ("switch" to null),
        "n3ds" to ("n3ds" to null),
        "psx" to ("disc" to rgb(0xc0, 0xc0, 0xc6)),
        "ps2" to ("disc" to rgb(0x30, 0x40, 0xa0)),
        "ps3" to ("disc" to rgb(0x30, 0x30, 0x34)),
        "psp" to ("disc" to rgb(0x80, 0x80, 0x88)),
        "psvita" to ("vita" to null),
        "xbox" to ("disc" to rgb(0x4a, 0x9a, 0x3a)),
        "xbox360" to ("disc" to rgb(0x6a, 0xb0, 0x30)),
        "mastersystem" to ("generic" to rgb(0x30, 0x30, 0x34)),
        "genesis" to ("generic" to rgb(0x2a, 0x2a, 0x2e)),
        "megadrive" to ("generic" to rgb(0x2a, 0x2a, 0x2e)),
        "gamegear" to ("generic" to rgb(0x30, 0x30, 0x34)),
        "segacd" to ("disc" to rgb(0x88, 0x88, 0x90)),
        "saturn" to ("disc" to rgb(0x90, 0x90, 0x98)),
        "dreamcast" to ("disc" to rgb(0xe0, 0xe0, 0xe4)),
        "emulators" to ("generic" to rgb(0x5a, 0x5a, 0x66)),
        "androidapps" to ("generic" to rgb(0x3a, 0x6a, 0x4a)),
        "snesna" to ("snes" to null),
    )

    val NAMES = mapOf(
        "gb" to "GAME BOY", "gbc" to "GAME BOY COLOR", "gba" to "GAME BOY ADVANCE", "nds" to "NINTENDO DS",
        "nes" to "NES", "famicom" to "FAMICOM", "snes" to "SUPER NES", "sfc" to "SUPER FAMICOM",
        "n64" to "NINTENDO 64", "gc" to "GAMECUBE", "wii" to "WII", "wiiu" to "WII U", "switch" to "SWITCH",
        "n3ds" to "3DS", "psx" to "PLAYSTATION", "ps2" to "PLAYSTATION 2", "ps3" to "PLAYSTATION 3",
        "psp" to "PSP", "psvita" to "PS VITA", "xbox" to "XBOX", "xbox360" to "XBOX 360",
        "mastersystem" to "MASTER SYSTEM", "genesis" to "GENESIS", "megadrive" to "MEGA DRIVE",
        "gamegear" to "GAME GEAR", "segacd" to "SEGA CD", "saturn" to "SATURN", "dreamcast" to "DREAMCAST",
        "gameandwatch" to "GAME & WATCH", "emulators" to "EMULATORS", "androidapps" to "ANDROID APPS",
        "snesna" to "SUPER NES",
    )

    val FIT_MODES = setOf("cover", "contain", "stretch")
    val PAPER = rgb(240, 238, 230)
    val DISC_PAPER = rgb(30, 30, 34)

    fun shellFor(system: String): Pair<String, Int> {
        val (kind, tint) = SYSTEMS[system] ?: ("generic" to null)
        return kind to (tint ?: SHELLS.getValue(kind).base)
    }

    private val shellCache = HashMap<String, Image>()
    private val cacheLock = Lock()

    /** Forget loaded shells (the art set changed). */
    fun clearCache() = cacheLock.withLock { shellCache.clear() }

    fun loadShell(assets: ArtAssets, kind: String): Image = cacheLock.withLock {
        shellCache.getOrPut(kind) { assets.image("shells/" + SHELLS.getValue(kind).png) ?: error("cannot decode shell $kind") }
    }

    /**
     * Where the label sits on a cart image of this system, if the image is one of our composites:
     * the shell's shape at any scale (make_carts writes them at 600 px). Null for discs and for
     * pictures of another shape.
     */
    fun labelRectFor(assets: ArtAssets, system: String, w: Int, h: Int): IntArray? {
        val kind = shellFor(system).first
        val rc = SHELLS[kind]?.label ?: return null
        val shell = try { loadShell(assets, kind) } catch (_: Exception) { return null }
        val want = shell.w.toDouble() / shell.h
        if (kotlin.math.abs(w.toDouble() / h - want) > want * 0.02) return null
        val kx = w.toDouble() / shell.w; val ky = h.toDouble() / shell.h
        return intArrayOf((rc.x * kx).roundToInt(), (rc.y * ky).roundToInt(), (rc.w * kx).roundToInt(), (rc.h * ky).roundToInt())
    }

    /** Neutral shell scaled per channel so the mean RGB of its opaque pixels lands on `tint`. */
    fun tintedShell(assets: ArtAssets, kind: String, tint: Int, finish: CartColours.Finish = CartColours.Finish.SOLID): Image {
        val src = loadShell(assets, kind)
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var n = 0
        for (c in src.p) {
            if ((c ushr 24) > 200) { sr += (c shr 16) and 0xff; sg += (c shr 8) and 0xff; sb += c and 0xff; n++ }
        }
        val fr = r(tint) / max(sr / max(n, 1), 1.0)
        val fg = g(tint) / max(sg / max(n, 1), 1.0)
        val fb = b(tint) / max(sb / max(n, 1), 1.0)
        val out = IntArray(src.w * src.h)
        for (i in out.indices) {
            val c = src.p[i]
            out[i] = (c and 0xff000000.toInt()) or
                (clip8(((c shr 16) and 0xff) * fr) shl 16) or
                (clip8(((c shr 8) and 0xff) * fg) shl 8) or
                clip8((c and 0xff) * fb)
        }
        when (finish) {
            CartColours.Finish.GOLD -> gold(src, out, tint)
            CartColours.Finish.GLITTER -> glitter(src, out)
            CartColours.Finish.TRANSLUCENT -> translucent(assets, kind, src, out, tint)
            else -> {}
        }
        return Image(src.w, src.h, out)
    }

    /** Which board shows through a clear cart of this kind (the same boards a turned-over cart shows). */
    private val CLEAR_BOARD = mapOf("gba" to "board", "gb" to "gb_board_empty", "gbc" to "gb_board_empty", "nds" to "nds_board")

    /** How much of a clear shell's colour is its own plastic; the rest is what shows through. */
    private const val CLEAR_PLASTIC = 0.70

    /**
     * See-through plastic (after Fragile's clear carts: the board drawn under a partly
     * transparent shell). The board is fitted to the shell; coloured plastic tints what is seen
     * through it, and where there is no board the far wall of the cart shows, darker. The shell's
     * own shading stays on top, so its ridges and edges still read. Opacity (alpha) is unchanged:
     * the cart is not see-through to the shelf behind it, only into itself.
     */
    private fun translucent(assets: ArtAssets, kind: String, src: Image, out: IntArray, tint: Int) {
        val board = CLEAR_BOARD[kind]?.let { name ->
            try {
                assets.image("boards/$name.png")?.let { b -> if (b.w == src.w && b.h == src.h) b else assets.scale(b, src.w, src.h) }?.p
            } catch (_: Exception) { null }
        }
        val tr = r(tint) / 255.0; val tg = g(tint) / 255.0; val tb = b(tint) / 255.0
        val label = SHELLS[kind]?.label // the paper label is opaque: nothing shows through it
        for (i in out.indices) {
            val a = src.p[i] ushr 24
            if (a == 0) continue
            if (label != null) {
                val x = i % src.w; val y = i / src.w
                if (x >= label.x - 2 && x < label.x + label.w + 2 && y >= label.y - 2 && y < label.y + label.h + 2) continue
            }
            val under = board?.get(i)?.takeIf { (it ushr 24) > 40 }
            // what is behind the plastic: the board, or the inside of the back shell
            val ur: Double; val ug: Double; val ub: Double
            if (under != null) { ur = ((under shr 16) and 0xff).toDouble(); ug = ((under shr 8) and 0xff).toDouble(); ub = (under and 0xff).toDouble() }
            else { ur = r(tint) * 0.45; ug = g(tint) * 0.45; ub = b(tint) * 0.45 }
            // coloured plastic filters it
            val fr = ur * (0.35 + 0.65 * tr); val fg = ug * (0.35 + 0.65 * tg); val fb = ub * (0.35 + 0.65 * tb)
            val c = out[i]
            out[i] = (c and 0xff000000.toInt()) or (mix((c shr 16) and 0xff, fr) shl 16) or (mix((c shr 8) and 0xff, fg) shl 8) or mix(c and 0xff, fb)
        }
    }

    private fun mix(front: Int, back: Double) = clip8(front * CLEAR_PLASTIC + back * (1 - CLEAR_PLASTIC))

    /**
     * Metal-plated look for the gold carts: the moulding's shading pushed harder (metal shows
     * its shape more than plastic does), warm highlights where the light catches, and a broad
     * diagonal glint across the face.
     */
    private fun gold(src: Image, out: IntArray, tint: Int) {
        val w = src.w; val h = src.h
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val c = src.p[i]
            if ((c ushr 24) == 0) continue
            val lum = (((c shr 16) and 0xff) * 3 + ((c shr 8) and 0xff) * 6 + (c and 0xff)) / 10.0
            val v = (lum - 128.0) / 128.0                         // the moulding's light and shade
            val glint = exp(-sq(((x - y * 0.55) / w) - 0.30) / 0.006) * 0.45 + exp(-sq(((x - y * 0.55) / w) - 0.62) / 0.002) * 0.25
            val k = 1.0 + 2.2 * v
            val spec = max(0.0, v - 0.04) * 2.4 + glint
            out[i] = (c and 0xff000000.toInt()) or (goldCh(r(tint), 1.0, k, spec) shl 16) or (goldCh(g(tint), 0.92, k, spec) shl 8) or goldCh(b(tint), 0.70, k, spec)
        }
    }

    private fun goldCh(base: Double, warm: Double, k: Double, spec: Double) = clip8(base * k * (1 - spec * 0.35) + 255 * spec * warm)

    /** Crystal-style glitter: fine bright sparkles through the plastic, the same on every build. */
    private fun glitter(src: Image, out: IntArray) {
        var seed = 0x2545F491L
        for (i in out.indices) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            if ((src.p[i] ushr 24) < 200) continue
            val roll = ((seed ushr 33) and 0xffff).toInt()
            if (roll < 700) { // about 1 pixel in 94
                val k = 0.35 + (roll / 700.0) * 0.6
                val c = out[i]
                fun to(v: Int, t: Int) = clip8(v + (t - v) * k)
                out[i] = (c and 0xff000000.toInt()) or (to((c shr 16) and 0xff, 250) shl 16) or (to((c shr 8) and 0xff, 252) shl 8) or to(c and 0xff, 255)
            }
        }
    }

    private fun sq(v: Double) = v * v

    /** Opaque copy with transparent areas turned into label paper (art drawn over the paper colour). */
    fun flatten(art: Image, paper: Int = PAPER): Image {
        val out = Image(art.w, art.h)
        val pr = (paper shr 16) and 0xff; val pg = (paper shr 8) and 0xff; val pb = paper and 0xff
        for (i in 0 until art.w * art.h) {
            val c = art.p[i]; val a = c ushr 24
            out.p[i] = if (a == 255) c else if (a == 0) paper or (0xff shl 24) else {
                fun ov(s: Int, d: Int) = (s * a + d * (255 - a) + 127) / 255
                (0xff shl 24) or (ov((c shr 16) and 0xff, pr) shl 16) or (ov((c shr 8) and 0xff, pg) shl 8) or ov(c and 0xff, pb)
            }
        }
        return out
    }

    /** `art` fitted to w x h: "cover" (crop at fx, fy), "contain" (letterboxed on paper) or "stretch". */
    fun fit(assets: ArtAssets, art: Image, w: Int, h: Int, mode: String, paper: Int = PAPER, fx: Double = 0.5, fy: Double = 0.5): Image {
        val flat = flatten(art, paper)
        when (mode) {
            "stretch" -> return assets.scale(flat, w, h)
            "contain" -> {
                val s = min(w.toDouble() / flat.w, h.toDouble() / flat.h)
                val r = assets.scale(flat, max(1, (flat.w * s).roundToInt()), max(1, (flat.h * s).roundToInt()))
                val out = Image(w, h)
                out.p.fill(paper or (0xff shl 24))
                val ox = (w - r.w) / 2; val oy = (h - r.h) / 2
                for (y in 0 until r.h) for (x in 0 until r.w) if (x + ox in 0 until w && y + oy in 0 until h) out.p[(y + oy) * w + x + ox] = r.p[y * r.w + x]
                return out
            }
        }
        val s = max(w.toDouble() / flat.w, h.toDouble() / flat.h)
        val r = assets.scale(flat, max(w, (flat.w * s).roundToInt()), max(h, (flat.h * s).roundToInt()))
        val left = ((r.w - w) * fx.coerceIn(0.0, 1.0)).roundToInt()
        val top = ((r.h - h) * fy.coerceIn(0.0, 1.0)).roundToInt()
        return r.crop(left, top, w, h)
    }

    /**
     * Shade label pixels by the shell's local luminance (clamped 0.8..1.2 of its mean) and
     * paste them into `out` at (ox, oy) through mask m (0..255), Pillow paste semantics.
     */
    private fun shadeAndPaste(out: IntArray, outW: Int, shell: IntArray, label: IntArray, lw: Int, lh: Int,
                              ox: Int, oy: Int, mask: (Int, Int) -> Int) {
        val lum = FloatArray(lw * lh)
        var sum = 0.0
        for (y in 0 until lh) for (x in 0 until lw) {
            val c = shell[(oy + y) * outW + ox + x]
            val l = (((c shr 16) and 0xff) + ((c shr 8) and 0xff) + (c and 0xff)) / 3f
            lum[y * lw + x] = l; sum += l
        }
        val ref = max(sum / lum.size, 1.0).toFloat()
        for (y in 0 until lh) for (x in 0 until lw) {
            val m = mask(x, y)
            if (m == 0) continue
            val shade = (lum[y * lw + x] / ref).coerceIn(0.8f, 1.2f)
            val a = label[y * lw + x]
            val sr = clip8(((a shr 16) and 0xff) * shade.toDouble())
            val sg = clip8(((a shr 8) and 0xff) * shade.toDouble())
            val sb = clip8((a and 0xff) * shade.toDouble())
            val i = (oy + y) * outW + ox + x
            val d = out[i]
            out[i] = (blend(d ushr 24, 255, m) shl 24) or
                (blend((d shr 16) and 0xff, sr, m) shl 16) or
                (blend((d shr 8) and 0xff, sg, m) shl 8) or
                blend(d and 0xff, sb, m)
        }
    }

    /** Where a system's label goes, for Cart Studio's preview: the shell's size, the label rectangle (null for a disc:
     *  the printed ring from [DISC_RING_IN] to [DISC_RING_OUT] of the radius) and the paper colour around a fitted picture. */
    class LabelArea(val kind: String, val w: Int, val h: Int, val label: Rect?, val paper: Int)

    const val DISC_RING_IN = 22.5 / 60
    const val DISC_RING_OUT = 58.5 / 60

    fun labelArea(assets: ArtAssets, system: String): LabelArea {
        val (kind, _) = shellFor(system)
        val shell = loadShell(assets, kind)
        return LabelArea(kind, shell.w, shell.h, SHELLS.getValue(kind).label, if (kind == "disc") DISC_PAPER else PAPER)
    }

    /** The blank shell a game's cart is built on (its real colour when `plastic` is known), for Cart Studio's preview. */
    fun blankShell(assets: ArtAssets, system: String, plastic: CartColours.Plastic?): Image {
        val (kind, tint) = shellFor(system)
        return tintedShell(assets, kind, plastic?.rgb?.let { it or (0xff shl 24) } ?: tint, plastic?.finish ?: CartColours.Finish.SOLID)
    }

    /** A cart (or disc) of this kind and colour with `art` on its label. */
    fun composite(assets: ArtAssets, kind: String, tint: Int, art: Image,
                  mode: String = "cover", fx: Double = 0.5, fy: Double = 0.5,
                  finish: CartColours.Finish = CartColours.Finish.SOLID): Image {
        val shell = tintedShell(assets, kind, tint, finish)
        val out = shell.p.copyOf()
        if (kind == "disc") {
            val size = shell.w
            val label = fit(assets, art, size, size, mode, DISC_PAPER, fx, fy).p
            val mask = discMask(size)
            shadeAndPaste(out, size, shell.p, label, size, size, 0, 0) { x, y -> mask[y * size + x] }
        } else {
            val rc = SHELLS.getValue(kind).label!!
            val label = fit(assets, art, rc.w, rc.h, mode, PAPER, fx, fy).p
            shadeAndPaste(out, shell.w, shell.p, label, rc.w, rc.h, rc.x, rc.y) { x, y ->
                if (inRounded(x, y, rc.w, rc.h, 5)) 255 else 0
            }
        }
        return Image(shell.w, shell.h, out)
    }

    /** Printed annulus 22.5/60 .. 58.5/60 of the radius, edges softened by a Gaussian (sigma 0.8). */
    private fun discMask(size: Int): IntArray {
        val c = size / 2.0
        val rOut = size / 2.0 * (58.5 / 60)
        val rIn = size / 2.0 * (22.5 / 60)
        val bin = FloatArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            val d = hypot(x - c + 0.5, y - c + 0.5)
            bin[y * size + x] = if (d <= rOut && d >= rIn) 255f else 0f
        }
        val k = FloatArray(7) { i -> exp(-((i - 3) * (i - 3)) / (2 * 0.8 * 0.8)).toFloat() }
        val ks = k.sum(); for (i in k.indices) k[i] /= ks
        val tmp = FloatArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            var s = 0f
            for (i in -3..3) s += bin[y * size + (x + i).coerceIn(0, size - 1)] * k[i + 3]
            tmp[y * size + x] = s
        }
        return IntArray(size * size) { idx ->
            val x = idx % size; val y = idx / size
            var s = 0f
            for (i in -3..3) s += tmp[(y + i).coerceIn(0, size - 1) * size + x] * k[i + 3]
            s.roundToInt().coerceIn(0, 255)
        }
    }

    private fun inRounded(x: Int, y: Int, w: Int, h: Int, r: Int): Boolean {
        val cx = when { x < r -> r; x > w - 1 - r -> w - 1 - r; else -> return true }
        val cy = when { y < r -> r; y > h - 1 - r -> h - 1 - r; else -> return true }
        val dx = x - cx; val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    private fun blend(dst: Int, src: Int, m: Int) = (dst * (255 - m) + src * m + 127) / 255
    private fun clip8(v: Double): Int = if (v <= 0.0) 0 else if (v >= 255.0) 255 else v.toInt()
    fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    private fun r(c: Int) = ((c shr 16) and 0xff).toDouble()
    private fun g(c: Int) = ((c shr 8) and 0xff).toDouble()
    private fun b(c: Int) = (c and 0xff).toDouble()
}

/** Shelf Life works on Face (one Int per channel); pictures are Images. */
fun Image.toFace(): Face {
    val rgba = IntArray(w * h * 4)
    for (i in 0 until w * h) {
        val c = p[i]
        rgba[i * 4] = (c shr 16) and 0xff; rgba[i * 4 + 1] = (c shr 8) and 0xff; rgba[i * 4 + 2] = c and 0xff; rgba[i * 4 + 3] = (c ushr 24) and 0xff
    }
    return Face(w, h, rgba)
}

fun Face.toImage(): Image = Image(w, h, IntArray(w * h) { i -> (rgba[i * 4 + 3] shl 24) or (rgba[i * 4] shl 16) or (rgba[i * 4 + 1] shl 8) or rgba[i * 4 + 2] })

/** Cart Studio's preview data, as IMadeDis Web reads it (GET /api/shell-info). */
fun ShellArt.LabelArea.toJson(): dev.imadedis.json.JSONObject = dev.imadedis.json.JSONObject()
    .put("kind", kind).put("w", w).put("h", h)
    .put("label", label?.let { dev.imadedis.json.JSONObject().put("x", it.x).put("y", it.y).put("w", it.w).put("h", it.h) } ?: dev.imadedis.json.JSONObject.NULL)
    .put("ringIn", ShellArt.DISC_RING_IN).put("ringOut", ShellArt.DISC_RING_OUT)
    .put("paper", "#" + (paper and 0xffffff).toString(16).padStart(6, '0'))
