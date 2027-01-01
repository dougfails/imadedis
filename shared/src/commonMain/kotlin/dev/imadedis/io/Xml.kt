package dev.imadedis.io

/**
 * A small, lenient XML reader for ES-DE's files (gamelists, es_systems.xml, es_find_rules.xml)
 * with the few DOM calls the library uses: [XmlDocument.documentElement], [XmlElement.tagName],
 * child elements, [XmlElement.textContent] and [XmlElement.getAttribute]. Lenient like ES-DE:
 * several root elements are fine (gamelists write <alternativeEmulator> beside <gameList>), the
 * XML declaration, comments, processing instructions, DOCTYPE and CDATA are understood, and no
 * DTD or external entity is ever loaded (these files come from shared storage).
 */
class XmlDocument(val documentElement: XmlElement)

class XmlElement(val tagName: String, private val attrs: Map<String, String>) {
    /** Child elements and text, in order (text as String). */
    val childNodes = ArrayList<Any>()

    fun getAttribute(name: String): String = attrs[name] ?: ""
    fun hasAttribute(name: String) = attrs.containsKey(name)
    val children: List<XmlElement> get() = childNodes.filterIsInstance<XmlElement>()

    /** All text inside, nested elements included (as DOM's textContent). */
    val textContent: String get() = StringBuilder().also { collect(it) }.toString()
    private fun collect(sb: StringBuilder) { for (n in childNodes) if (n is String) sb.append(n) else (n as XmlElement).collect(sb) }
}

class XmlException(message: String) : Exception(message)

object XmlReader {
    /** Everything in `text` under one made-up root element (so several roots are fine). */
    fun parseLenient(text: String, rootName: String = "imadedis-root"): XmlDocument {
        val root = XmlElement(rootName, emptyMap())
        val stack = ArrayList<XmlElement>().apply { add(root) }
        val s = text
        var i = if (s.startsWith('﻿')) 1 else 0
        val sb = StringBuilder()
        fun flushText() {
            if (sb.isNotEmpty()) { stack.last().childNodes += decode(sb.toString()); sb.clear() }
        }
        while (i < s.length) {
            val c = s[i]
            if (c != '<') { sb.append(c); i++; continue }
            when {
                s.startsWith("<!--", i) -> { flushText(); i = s.indexOf("-->", i + 4).let { if (it < 0) s.length else it + 3 } }
                s.startsWith("<![CDATA[", i) -> {
                    val end = s.indexOf("]]>", i + 9).let { if (it < 0) s.length else it }
                    flushText(); stack.last().childNodes += s.substring(i + 9, end); i = end + 3
                }
                s.startsWith("<?", i) -> { flushText(); i = s.indexOf("?>", i + 2).let { if (it < 0) s.length else it + 2 } }
                s.startsWith("<!", i) -> { flushText(); i = skipDeclaration(s, i) }
                s.startsWith("</", i) -> {
                    flushText()
                    val end = s.indexOf('>', i).let { if (it < 0) s.length else it }
                    val name = s.substring(i + 2, end).trim()
                    // close up to the matching element (tolerates a missing close tag in between)
                    val at = stack.indexOfLast { it.tagName == name }
                    if (at > 0) while (stack.size > at) stack.removeAt(stack.size - 1)
                    i = end + 1
                }
                else -> {
                    flushText()
                    val end = tagEnd(s, i)
                    var body = s.substring(i + 1, end)
                    val selfClosing = body.endsWith("/")
                    if (selfClosing) body = body.dropLast(1)
                    val (name, attrs) = parseTag(body)
                    if (name.isEmpty()) throw XmlException("empty tag at $i")
                    val e = XmlElement(name, attrs)
                    stack.last().childNodes += e
                    if (!selfClosing) stack += e
                    i = end + 1
                }
            }
        }
        flushText()
        return XmlDocument(root)
    }

    /** The '>' that ends a tag, skipping '>' inside quoted attribute values. */
    private fun tagEnd(s: String, from: Int): Int {
        var q = 0.toChar()
        for (j in from + 1 until s.length) {
            val c = s[j]
            if (q != 0.toChar()) { if (c == q) q = 0.toChar() }
            else if (c == '"' || c == '\'') q = c
            else if (c == '>') return j
        }
        throw XmlException("unclosed tag at $from")
    }

    private fun skipDeclaration(s: String, from: Int): Int {
        var depth = 0
        for (j in from until s.length) when (s[j]) {
            '[' -> depth++
            ']' -> depth--
            '>' -> if (depth <= 0) return j + 1
        }
        return s.length
    }

    private fun parseTag(body: String): Pair<String, Map<String, String>> {
        var j = 0
        while (j < body.length && !body[j].isWhitespace()) j++
        val name = body.substring(0, j)
        val attrs = LinkedHashMap<String, String>()
        while (j < body.length) {
            while (j < body.length && body[j].isWhitespace()) j++
            val ks = j
            while (j < body.length && body[j] != '=' && !body[j].isWhitespace()) j++
            val key = body.substring(ks, j)
            while (j < body.length && body[j].isWhitespace()) j++
            if (j < body.length && body[j] == '=') {
                j++
                while (j < body.length && body[j].isWhitespace()) j++
                if (j < body.length && (body[j] == '"' || body[j] == '\'')) {
                    val q = body[j]; val vs = ++j
                    while (j < body.length && body[j] != q) j++
                    attrs[key] = decode(body.substring(vs, j)); j++
                } else {
                    val vs = j
                    while (j < body.length && !body[j].isWhitespace()) j++
                    attrs[key] = decode(body.substring(vs, j))
                }
            } else if (key.isNotEmpty()) attrs[key] = ""
        }
        return name to attrs
    }

    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

    /** XML's five named entities and numeric character references; anything else stays as written. */
    fun decode(t: String): String {
        if (!t.contains('&')) return t
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '&') {
                val semi = t.indexOf(';', i)
                if (semi > i && semi - i <= 10) {
                    val ent = t.substring(i + 1, semi)
                    val rep = when {
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { codePoint(it) }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { codePoint(it) }
                        else -> NAMED[ent]
                    }
                    if (rep != null) { sb.append(rep); i = semi + 1; continue }
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    private fun codePoint(cp: Int): String = if (cp < 0x10000) cp.toChar().toString() else {
        val v = cp - 0x10000
        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
}
