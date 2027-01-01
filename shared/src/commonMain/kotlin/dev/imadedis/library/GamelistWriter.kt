package dev.imadedis.library

import dev.imadedis.io.File

/**
 * Small text-level edits to an ES-DE gamelist.xml. The file is not re-serialised: only the one
 * field in the one <game>/<folder> block changes, so ES-DE's layout, the <alternativeEmulator>
 * header and everything else stay byte-for-byte as they were.
 */
object GamelistWriter {
    private val BLOCK = Regex("""<(game|folder)(\s[^>]*)?>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
    private val PATH = Regex("""<path>(.*?)</path>""", RegexOption.DOT_MATCHES_ALL)

    /**
     * Set `field` to `value` (null removes it) in the entry for `rel` (ROM-relative path, no "./").
     * A missing entry is created as <game> (or <folder> when `folder`) with `name`, unless removing.
     * Returns the new text, or null when nothing changed.
     */
    fun setField(text: String?, romDir: File, rel: String, folder: Boolean, field: String, value: String?, name: String?): String? {
        val src = text?.takeIf { it.isNotBlank() } ?: "<?xml version=\"1.0\"?>\n<gameList>\n</gameList>\n"
        val fieldRe = Regex("""([ \t]*)<$field>(.*?)</$field>[ \t]*\r?\n?|([ \t]*)<$field\s*/>[ \t]*\r?\n?""", RegexOption.DOT_MATCHES_ALL)
        for (m in BLOCK.findAll(src)) {
            val body = m.groupValues[3]
            val rawPath = PATH.find(body)?.groupValues?.get(1) ?: continue
            if (Gamelist.normalize(unescape(rawPath), romDir) != rel) continue
            val bodyStart = m.range.first + m.value.indexOf('>') + 1
            val existing = fieldRe.find(body)
            val newBody = when {
                existing != null && value == null -> body.removeRange(existing.range)
                existing != null -> {
                    if (unescape(existing.groupValues[2]) == value) return null
                    val indent = existing.groupValues[1].ifEmpty { existing.groupValues[3] }
                    val nl = if (existing.value.endsWith("\n")) (if (existing.value.endsWith("\r\n")) "\r\n" else "\n") else ""
                    body.replaceRange(existing.range, "$indent<$field>${escape(value!!)}</$field>$nl")
                }
                value == null -> return null
                else -> {
                    // insert after the last child, keeping the block's indentation
                    val indent = Regex("""\n([ \t]*)<path>""").find(body)?.groupValues?.get(1) ?: "\t\t"
                    val trimmedEnd = body.trimEnd(' ', '\t')
                    trimmedEnd + "$indent<$field>${escape(value)}</$field>\n" + body.substring(trimmedEnd.length)
                }
            }
            return src.substring(0, bodyStart) + newBody + src.substring(bodyStart + body.length)
        }
        if (value == null) return null
        // no entry yet: add one before </gameList>
        val close = src.lastIndexOf("</gameList>")
        val tag = if (folder) "folder" else "game"
        val entry = buildString {
            append("\t<$tag>\n\t\t<path>./${escape(rel)}</path>\n")
            if (!name.isNullOrBlank()) append("\t\t<name>${escape(name)}</name>\n")
            append("\t\t<$field>${escape(value)}</$field>\n\t</$tag>\n")
        }
        if (close < 0) return src.trimEnd() + "\n<gameList>\n$entry</gameList>\n"
        val lineStart = src.lastIndexOf('\n', close - 1) + 1
        val insertAt = if (src.substring(lineStart, close).isBlank()) lineStart else close
        return src.substring(0, insertAt) + entry + src.substring(insertAt)
    }

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace(Regex("&#(\\d+);")) { it.groupValues[1].toInt().toChar().toString() }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { it.groupValues[1].toInt(16).toChar().toString() }
        .replace("&amp;", "&").trim()
}
