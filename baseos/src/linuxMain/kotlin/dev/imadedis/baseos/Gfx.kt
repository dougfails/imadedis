package dev.imadedis.baseos

import kotlinx.cinterop.*
import platform.posix.*

/**
 * GLES2 drawing on a [Screen] (BaseOS: the Mali's EGL on /dev/fb0; desktop: an SDL window): textured
 * rectangles and quads in layout pixels (top-left origin, `width` x `height`), stretched to the
 * screen's real pixels. GL is looked up with dlopen/dlsym (libGLESv2.so.2), nothing linked at build time.
 */
class Gfx(private val screen: Screen, val width: Int, val height: Int) {
    private val gl = Lib("libGLESv2.so.2")

    // ---- GLES2
    private val glViewport = gl.fn<(Int, Int, Int, Int) -> Unit>("glViewport")
    private val glClearColor = gl.fn<(Float, Float, Float, Float) -> Unit>("glClearColor")
    private val glClear = gl.fn<(UInt) -> Unit>("glClear")
    private val glCreateShader = gl.fn<(UInt) -> UInt>("glCreateShader")
    private val glShaderSource = gl.fn<(UInt, Int, CPointer<CPointerVar<ByteVar>>?, CPointer<IntVar>?) -> Unit>("glShaderSource")
    private val glCompileShader = gl.fn<(UInt) -> Unit>("glCompileShader")
    private val glGetShaderiv = gl.fn<(UInt, UInt, CPointer<IntVar>?) -> Unit>("glGetShaderiv")
    private val glGetShaderInfoLog = gl.fn<(UInt, Int, CPointer<IntVar>?, CPointer<ByteVar>?) -> Unit>("glGetShaderInfoLog")
    private val glCreateProgram = gl.fn<() -> UInt>("glCreateProgram")
    private val glAttachShader = gl.fn<(UInt, UInt) -> Unit>("glAttachShader")
    private val glBindAttribLocation = gl.fn<(UInt, UInt, CPointer<ByteVar>?) -> Unit>("glBindAttribLocation")
    private val glLinkProgram = gl.fn<(UInt) -> Unit>("glLinkProgram")
    private val glUseProgram = gl.fn<(UInt) -> Unit>("glUseProgram")
    private val glGetUniformLocation = gl.fn<(UInt, CPointer<ByteVar>?) -> Int>("glGetUniformLocation")
    private val glUniform1i = gl.fn<(Int, Int) -> Unit>("glUniform1i")
    private val glUniform1f = gl.fn<(Int, Float) -> Unit>("glUniform1f")
    private val glGenTextures = gl.fn<(Int, CPointer<UIntVar>?) -> Unit>("glGenTextures")
    private val glDeleteTextures = gl.fn<(Int, CPointer<UIntVar>?) -> Unit>("glDeleteTextures")
    private val glBindTexture = gl.fn<(UInt, UInt) -> Unit>("glBindTexture")
    private val glTexParameteri = gl.fn<(UInt, UInt, Int) -> Unit>("glTexParameteri")
    private val glTexImage2D = gl.fn<(UInt, Int, Int, Int, Int, Int, UInt, UInt, COpaquePointer?) -> Unit>("glTexImage2D")
    private val glTexSubImage2D = gl.fn<(UInt, Int, Int, Int, Int, Int, UInt, UInt, COpaquePointer?) -> Unit>("glTexSubImage2D")
    private val glPixelStorei = gl.fn<(UInt, Int) -> Unit>("glPixelStorei")
    private val glEnable = gl.fn<(UInt) -> Unit>("glEnable")
    private val glBlendFunc = gl.fn<(UInt, UInt) -> Unit>("glBlendFunc")
    private val glVertexAttribPointer = gl.fn<(UInt, Int, UInt, UByte, Int, COpaquePointer?) -> Unit>("glVertexAttribPointer")
    private val glEnableVertexAttribArray = gl.fn<(UInt) -> Unit>("glEnableVertexAttribArray")
    private val glDrawArrays = gl.fn<(UInt, Int, Int) -> Unit>("glDrawArrays")
    private val glGetString = gl.fn<(UInt) -> CPointer<ByteVar>?>("glGetString")

    private var program = 0u
    private var uAlpha = 0
    private var uTint = 0
    private val glUniform4f by lazy { gl.fn<(Int, Float, Float, Float, Float) -> Unit>("glUniform4f") }
    private var white: Texture? = null
    private val glScissor by lazy { gl.fn<(Int, Int, Int, Int) -> Unit>("glScissor") }
    private val glDisable by lazy { gl.fn<(UInt) -> Unit>("glDisable") }
    /** Vertex data (x, y, u, v per vertex): 4 vertices for a rectangle, up to [MAX_QUADS] x 6 for [quads]. */
    private val verts = nativeHeap.allocArray<FloatVar>(MAX_QUADS * 6 * 4)

    val renderer: String

    init {
        renderer = listOf(0x1F00u, 0x1F01u, 0x1F02u).joinToString(" / ") { glGetString(it)?.toKString() ?: "?" }
        program = makeProgram()
        glUseProgram(program)
        memScoped { glUniform1i(glGetUniformLocation(program, "tex".cstr.ptr), 0) }
        uAlpha = memScoped { glGetUniformLocation(program, "alpha".cstr.ptr) }
        uTint = memScoped { glGetUniformLocation(program, "tint".cstr.ptr) }
        glUniform4f(uTint, 1f, 1f, 1f, 1f)
        glViewport(0, 0, screen.pixelW, screen.pixelH)
        glEnable(0x0BE2u) // GL_BLEND
        glBlendFunc(0x0302u, 0x0303u) // SRC_ALPHA, ONE_MINUS_SRC_ALPHA
        glPixelStorei(0x0CF5u, 1) // GL_UNPACK_ALIGNMENT
        glEnableVertexAttribArray(0u); glEnableVertexAttribArray(1u)
        glVertexAttribPointer(0u, 2, 0x1406u, 0u, 16, verts)               // pos (GL_FLOAT)
        glVertexAttribPointer(1u, 2, 0x1406u, 0u, 16, (verts + 2)!!)       // uv
    }

    private fun MemScope.ints(vararg v: Int): CPointer<IntVar> = allocArray<IntVar>(v.size).also { for (i in v.indices) it[i] = v[i] }

    private fun shader(type: UInt, src: String): UInt = memScoped {
        val s = glCreateShader(type)
        val p = allocArrayOf(src.cstr.ptr)
        glShaderSource(s, 1, p, null)
        glCompileShader(s)
        val ok = alloc<IntVar>()
        glGetShaderiv(s, 0x8B81u, ok.ptr) // GL_COMPILE_STATUS
        if (ok.value == 0) {
            val buf = allocArray<ByteVar>(1024)
            glGetShaderInfoLog(s, 1024, null, buf)
            error("shader: ${buf.toKString()}")
        }
        s
    }

    private fun makeProgram(): UInt = memScoped {
        val vs = shader(0x8B31u, """
            attribute vec2 pos; attribute vec2 uv; varying vec2 v;
            void main() { v = uv; gl_Position = vec4(pos, 0.0, 1.0); }
        """.trimIndent())
        val fs = shader(0x8B30u, """
            precision mediump float; varying vec2 v; uniform sampler2D tex; uniform float alpha; uniform vec4 tint;
            void main() { vec4 c = texture2D(tex, v) * tint; gl_FragColor = vec4(c.rgb, c.a * alpha); }
        """.trimIndent())
        val p = glCreateProgram()
        glAttachShader(p, vs); glAttachShader(p, fs)
        glBindAttribLocation(p, 0u, "pos".cstr.ptr); glBindAttribLocation(p, 1u, "uv".cstr.ptr)
        glLinkProgram(p)
        p
    }

    class Texture(val id: UInt, val w: Int, val h: Int)

    fun texture(pic: Picture): Texture = texture(pic.w, pic.h, pic.rgba)
    fun texture(img: dev.imadedis.image.Image): Texture = texture(img.w, img.h, img.toRgbaBytes())

    fun texture(w: Int, h: Int, rgba: ByteArray): Texture = memScoped {
        val id = alloc<UIntVar>()
        glGenTextures(1, id.ptr)
        glBindTexture(0x0DE1u, id.value) // GL_TEXTURE_2D
        for ((k, v) in listOf(0x2801u to 0x2601, 0x2800u to 0x2601, 0x2802u to 0x812F, 0x2803u to 0x812F))
            glTexParameteri(0x0DE1u, k, v) // LINEAR filters, CLAMP_TO_EDGE
        rgba.usePinned { glTexImage2D(0x0DE1u, 0, 0x1908, w, h, 0, 0x1908u, 0x1401u, it.addressOf(0)) } // RGBA, UNSIGNED_BYTE
        Texture(id.value, w, h)
    }

    /** New pixels for a texture of the same size (a video's next picture), without making a new one. */
    fun update(t: Texture, rgba: ByteArray) {
        glBindTexture(0x0DE1u, t.id)
        rgba.usePinned { glTexSubImage2D(0x0DE1u, 0, 0, 0, t.w, t.h, 0x1908u, 0x1401u, it.addressOf(0)) }
    }

    fun delete(t: Texture) = memScoped { val id = alloc<UIntVar>(); id.value = t.id; glDeleteTextures(1, id.ptr) }

    fun clear(r: Float, g: Float, b: Float) { glClearColor(r, g, b, 1f); glClear(0x4000u) }

    /** `t` stretched over the screen rectangle x, y, w, h (pixels, top-left origin). */
    /** Only draw above `y` (screen pixels from the top) until [unclip]: a cart going into the slot. */
    fun clipAbove(y: Float) {
        glEnable(0x0C11u) // GL_SCISSOR_TEST
        val k = screen.pixelH.toFloat() / height
        val yy = (y * k).toInt().coerceIn(0, screen.pixelH)
        glScissor(0, screen.pixelH - yy, screen.pixelW, yy) // GL counts from the bottom, in real pixels
    }

    /** Only draw below `y` until [unclip] (the grid under the title). */
    fun clipBelow(y: Float) = clipBetween(y, height.toFloat())

    /** Only draw between `top` and `bottom` (screen pixels from the top) until [unclip] (the list panel). */
    fun clipBetween(top: Float, bottom: Float) {
        glEnable(0x0C11u)
        val k = screen.pixelH.toFloat() / height
        val t = (top * k).toInt().coerceIn(0, screen.pixelH); val b = (bottom * k).toInt().coerceIn(t, screen.pixelH)
        glScissor(0, screen.pixelH - b, screen.pixelW, b - t)
    }

    fun unclip() { glDisable(0x0C11u) }

    /** A solid rectangle in `argb`. */
    fun rect(x: Float, y: Float, w: Float, h: Float, argb: Int) {
        val t = white ?: texture(1, 1, byteArrayOf(-1, -1, -1, -1)).also { white = it }
        glUniform4f(uTint, ((argb shr 16) and 0xff) / 255f, ((argb shr 8) and 0xff) / 255f, (argb and 0xff) / 255f, 1f)
        draw(t, x, y, w, h, ((argb ushr 24) and 0xff) / 255f)
        glUniform4f(uTint, 1f, 1f, 1f, 1f)
    }

    fun draw(t: Texture, x: Float, y: Float, w: Float, h: Float, alpha: Float = 1f) {
        val l = x / width * 2 - 1; val r = (x + w) / width * 2 - 1
        val top = 1 - y / height * 2; val bot = 1 - (y + h) / height * 2
        val v = floatArrayOf(l, bot, 0f, 1f, r, bot, 1f, 1f, l, top, 0f, 0f, r, top, 1f, 0f)
        for (i in 0 until 16) verts[i] = v[i]
        glBindTexture(0x0DE1u, t.id)
        glUniform1f(uAlpha, alpha)
        glDrawArrays(0x0005u, 0, 4) // TRIANGLE_STRIP
    }

    /**
     * Textured quads with any corners (rotated, sheared): `q` holds per quad its four corners in
     * screen pixels with their texture coordinates, x, y, u, v each, in the order top-left,
     * top-right, bottom-left, bottom-right. Drawn as two triangles each.
     */
    fun quads(t: Texture, q: FloatArray, count: Int, alpha: Float = 1f) {
        val n = minOf(count, MAX_QUADS)
        var o = 0
        for (k in 0 until n) {
            val b = k * 16
            for (corner in intArrayOf(0, 1, 2, 1, 3, 2)) {
                val c = b + corner * 4
                verts[o++] = q[c] / width * 2 - 1; verts[o++] = 1 - q[c + 1] / height * 2
                verts[o++] = q[c + 2]; verts[o++] = q[c + 3]
            }
        }
        glBindTexture(0x0DE1u, t.id)
        glUniform1f(uAlpha, alpha)
        glDrawArrays(0x0004u, 0, n * 6) // TRIANGLES
    }

    private val glReadPixels by lazy { gl.fn<(Int, Int, Int, Int, UInt, UInt, COpaquePointer?) -> Unit>("glReadPixels") }

    /** The frame drawn so far (before [swap]) as an image, top row first: remote screenshots for testing. */
    fun readPixels(): dev.imadedis.image.Image {
        val w = screen.pixelW; val h = screen.pixelH
        val buf = ByteArray(w * h * 4)
        buf.usePinned { glReadPixels(0, 0, w, h, 0x1908u, 0x1401u, it.addressOf(0)) } // RGBA, UNSIGNED_BYTE
        val p = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val o = ((h - 1 - y) * w + x) * 4 // GL's rows start at the bottom
            p[y * w + x] = (0xff shl 24) or ((buf[o].toInt() and 0xff) shl 16) or ((buf[o + 1].toInt() and 0xff) shl 8) or (buf[o + 2].toInt() and 0xff)
        }
        return dev.imadedis.image.Image(w, h, p)
    }

    fun swap() = screen.swap()
    fun hide() = screen.hide()
    fun show() = screen.show()

    /** Let go of the screen (before handing it to RetroArch): a black frame, then the screen closed. */
    fun release() {
        clear(0f, 0f, 0f); swap(); clear(0f, 0f, 0f); swap()
        screen.release()
    }
}

private const val MAX_QUADS = 64
