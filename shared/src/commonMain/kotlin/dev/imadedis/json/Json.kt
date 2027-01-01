package dev.imadedis.json

/**
 * The part of org.json (Android's flavour) that IMadeDis uses, in common Kotlin, so the shared
 * library code reads and writes settings.json, gamelist overlays, sync files and the play log
 * the same way on every platform. Values: String, Boolean, Int, Long, Double, JSONObject,
 * JSONArray and [JSONObject.NULL]. Keys keep their insertion order, as on Android.
 */
class JSONException(message: String) : Exception(message)

class JSONObject() {
    private val map = LinkedHashMap<String, Any>()

    constructor(text: String) : this() {
        val v = Parser(text).parseTop()
        if (v !is JSONObject) throw JSONException("not a JSON object")
        map.putAll(v.map)
    }

    constructor(from: Map<String, Any?>) : this() {
        for ((k, v) in from) wrap(v)?.let { map[k] = it }
    }

    fun length() = map.size
    fun has(key: String) = map.containsKey(key)
    fun keys(): Iterator<String> = map.keys.toList().iterator()
    fun names(): JSONArray? = if (map.isEmpty()) null else JSONArray(map.keys.toList())
    fun remove(key: String): Any? = map.remove(key)
    fun isNull(key: String) = map[key].let { it == null || it === NULL }

    fun put(key: String, value: Any?): JSONObject {
        val w = wrap(value)
        if (w == null) map.remove(key) else map[key] = w
        return this
    }
    fun put(key: String, value: Boolean) = put(key, value as Any?)
    fun put(key: String, value: Int) = put(key, value as Any?)
    fun put(key: String, value: Long) = put(key, value as Any?)
    fun put(key: String, value: Double) = put(key, value as Any?)
    fun putOpt(key: String?, value: Any?): JSONObject { if (key != null && value != null) put(key, value); return this }

    fun opt(key: String): Any? = map[key]
    fun get(key: String): Any = map[key] ?: throw JSONException("no value for $key")

    fun optString(key: String, fallback: String = ""): String = map[key].let { if (it == null || it === NULL) fallback else str(it) }
    fun getString(key: String): String = get(key).let { if (it === NULL) throw JSONException("$key is null") else str(it) }
    fun optBoolean(key: String, fallback: Boolean = false): Boolean = toBoolean(map[key]) ?: fallback
    fun getBoolean(key: String): Boolean = toBoolean(get(key)) ?: throw JSONException("$key is not a boolean")
    fun optInt(key: String, fallback: Int = 0): Int = toDouble(map[key])?.toInt() ?: fallback
    fun getInt(key: String): Int = toDouble(get(key))?.toInt() ?: throw JSONException("$key is not a number")
    fun optLong(key: String, fallback: Long = 0L): Long = toLong(map[key]) ?: fallback
    fun getLong(key: String): Long = toLong(get(key)) ?: throw JSONException("$key is not a number")
    fun optDouble(key: String, fallback: Double = Double.NaN): Double = toDouble(map[key]) ?: fallback
    fun getDouble(key: String): Double = toDouble(get(key)) ?: throw JSONException("$key is not a number")
    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun getJSONObject(key: String): JSONObject = map[key] as? JSONObject ?: throw JSONException("$key is not an object")
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun getJSONArray(key: String): JSONArray = map[key] as? JSONArray ?: throw JSONException("$key is not an array")

    /** A copy of the values as plain Kotlin (nested objects and arrays become maps and lists). */
    fun toMap(): Map<String, Any?> = map.mapValues { (_, v) -> unwrap(v) }

    override fun toString(): String = StringBuilder().also { write(it, this, -1, 0) }.toString()
    fun toString(indentSpaces: Int): String = StringBuilder().also { write(it, this, indentSpaces, 0) }.toString()
    override fun equals(other: Any?) = other is JSONObject && other.map == map
    override fun hashCode() = map.hashCode()

    internal fun entries() = map.entries

    companion object {
        /** JSON null (org.json's JSONObject.NULL): prints as null, equals null. */
        val NULL: Any = object {
            override fun toString() = "null"
            override fun equals(other: Any?) = other == null || other === this
            override fun hashCode() = 0
        }

        fun quote(s: String): String = StringBuilder().also { quoteTo(it, s) }.toString()
    }
}

class JSONArray() {
    private val list = ArrayList<Any>()

    constructor(text: String) : this() {
        val v = Parser(text).parseTop()
        if (v !is JSONArray) throw JSONException("not a JSON array")
        list.addAll(v.list)
    }

    constructor(from: Collection<Any?>) : this() { for (v in from) list += wrap(v) ?: JSONObject.NULL }

    fun length() = list.size
    fun put(value: Any?): JSONArray { list += wrap(value) ?: JSONObject.NULL; return this }
    fun put(value: Int) = put(value as Any?)
    fun put(value: Long) = put(value as Any?)
    fun put(value: Boolean) = put(value as Any?)
    fun put(value: Double) = put(value as Any?)
    fun put(index: Int, value: Any?): JSONArray {
        while (list.size <= index) list += JSONObject.NULL
        list[index] = wrap(value) ?: JSONObject.NULL
        return this
    }
    fun remove(index: Int): Any? = if (index in list.indices) list.removeAt(index) else null
    fun opt(i: Int): Any? = list.getOrNull(i)
    fun get(i: Int): Any = list.getOrNull(i) ?: throw JSONException("index $i out of range")
    fun isNull(i: Int) = list.getOrNull(i).let { it == null || it === JSONObject.NULL }
    fun optString(i: Int, fallback: String = ""): String = list.getOrNull(i).let { if (it == null || it === JSONObject.NULL) fallback else str(it) }
    fun getString(i: Int): String = str(get(i))
    fun optInt(i: Int, fallback: Int = 0): Int = toDouble(list.getOrNull(i))?.toInt() ?: fallback
    fun getInt(i: Int): Int = toDouble(get(i))?.toInt() ?: throw JSONException("$i is not a number")
    fun optLong(i: Int, fallback: Long = 0L): Long = toLong(list.getOrNull(i)) ?: fallback
    fun getLong(i: Int): Long = toLong(get(i)) ?: throw JSONException("$i is not a number")
    fun optDouble(i: Int, fallback: Double = Double.NaN): Double = toDouble(list.getOrNull(i)) ?: fallback
    fun optBoolean(i: Int, fallback: Boolean = false): Boolean = toBoolean(list.getOrNull(i)) ?: fallback
    fun optJSONObject(i: Int): JSONObject? = list.getOrNull(i) as? JSONObject
    fun getJSONObject(i: Int): JSONObject = list.getOrNull(i) as? JSONObject ?: throw JSONException("$i is not an object")
    fun optJSONArray(i: Int): JSONArray? = list.getOrNull(i) as? JSONArray
    fun getJSONArray(i: Int): JSONArray = list.getOrNull(i) as? JSONArray ?: throw JSONException("$i is not an array")

    fun toList(): List<Any?> = list.map { unwrap(it) }

    override fun toString(): String = StringBuilder().also { write(it, this, -1, 0) }.toString()
    fun toString(indentSpaces: Int): String = StringBuilder().also { write(it, this, indentSpaces, 0) }.toString()
    override fun equals(other: Any?) = other is JSONArray && other.list == list
    override fun hashCode() = list.hashCode()

    internal fun items(): List<Any> = list
}

// ---------------------------------------------------------------- values

private fun wrap(v: Any?): Any? = when (v) {
    null -> null
    is JSONObject, is JSONArray, is String, is Boolean, is Int, is Long, is Double -> v
    is Float -> v.toDouble()
    is Short -> v.toInt()
    is Byte -> v.toInt()
    is Number -> v.toDouble()
    is Map<*, *> -> JSONObject().also { o -> for ((k, x) in v) if (k != null) o.put(k.toString(), x) }
    is Collection<*> -> JSONArray(v)
    is Array<*> -> JSONArray(v.toList())
    else -> if (v === JSONObject.NULL) v else v.toString()
}

private fun unwrap(v: Any?): Any? = when (v) {
    is JSONObject -> v.toMap()
    is JSONArray -> v.toList()
    else -> if (v === JSONObject.NULL) null else v
}

private fun str(v: Any): String = when (v) {
    is Double -> numberText(v)
    else -> v.toString()
}

private fun toBoolean(v: Any?): Boolean? = when (v) {
    is Boolean -> v
    is String -> when (v.lowercase()) { "true" -> true; "false" -> false; else -> null }
    else -> null
}

private fun toDouble(v: Any?): Double? = when (v) {
    is Int -> v.toDouble()
    is Long -> v.toDouble()
    is Double -> v
    is String -> v.trim().toDoubleOrNull()
    else -> null
}

private fun toLong(v: Any?): Long? = when (v) {
    is Int -> v.toLong()
    is Long -> v
    is Double -> v.toLong()
    is String -> v.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
    else -> null
}

/** Android's org.json: whole doubles print without ".0" when they fit a long. */
private fun numberText(d: Double): String {
    if (d.isNaN() || d.isInfinite()) throw JSONException("not a finite number: $d")
    if (d == d.toLong().toDouble() && kotlin.math.abs(d) < 9.0e15) return d.toLong().toString()
    return d.toString()
}

// ---------------------------------------------------------------- writing

private fun quoteTo(sb: StringBuilder, s: String) {
    sb.append('"')
    for (c in s) when (c) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '/' -> sb.append("\\/") // as Android's org.json does
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        '\b' -> sb.append("\\b")
        '\u000C' -> sb.append("\\f")
        else -> if (c < ' ' || c == ' ' || c == ' ') {
            sb.append("\\u"); sb.append(c.code.toString(16).padStart(4, '0'))
        } else sb.append(c)
    }
    sb.append('"')
}

private fun write(sb: StringBuilder, v: Any?, indent: Int, depth: Int) {
    fun newline(d: Int) { if (indent >= 0) { sb.append('\n'); repeat(indent * d) { sb.append(' ') } } }
    when (v) {
        null -> sb.append("null")
        is JSONObject -> {
            if (v.length() == 0) { sb.append("{}"); return }
            sb.append('{')
            var first = true
            for ((k, x) in v.entries()) {
                if (!first) sb.append(',')
                first = false
                newline(depth + 1)
                quoteTo(sb, k); sb.append(if (indent >= 0) ": " else ":")
                write(sb, x, indent, depth + 1)
            }
            newline(depth); sb.append('}')
        }
        is JSONArray -> {
            if (v.length() == 0) { sb.append("[]"); return }
            sb.append('[')
            var first = true
            for (x in v.items()) {
                if (!first) sb.append(',')
                first = false
                newline(depth + 1)
                write(sb, x, indent, depth + 1)
            }
            newline(depth); sb.append(']')
        }
        is String -> quoteTo(sb, v)
        is Double -> sb.append(numberText(v))
        else -> sb.append(v.toString())
    }
}

// ---------------------------------------------------------------- reading

private class Parser(val s: String) {
    var i = 0

    fun parseTop(): Any {
        skip()
        val v = value()
        skip()
        if (i < s.length) throw err("unexpected text after the value")
        return v
    }

    fun err(m: String) = JSONException("$m at character $i")

    fun skip() {
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '﻿') i++ else break
        }
    }

    fun value(): Any {
        if (i >= s.length) throw err("unexpected end")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", JSONObject.NULL)
            else -> if (c == '-' || c in '0'..'9') number() else throw err("unexpected '$c'")
        }
    }

    fun word(w: String, v: Any): Any {
        if (!s.startsWith(w, i)) throw err("expected $w")
        i += w.length
        return v
    }

    fun obj(): JSONObject {
        val o = JSONObject()
        i++; skip()
        if (i < s.length && s[i] == '}') { i++; return o }
        while (true) {
            skip()
            if (i >= s.length || s[i] != '"') throw err("expected a key")
            val k = string()
            skip()
            if (i >= s.length || s[i] != ':') throw err("expected ':'")
            i++; skip()
            o.put(k, value())
            skip()
            if (i >= s.length) throw err("unclosed object")
            when (s[i]) {
                ',' -> i++
                '}' -> { i++; return o }
                else -> throw err("expected ',' or '}'")
            }
        }
    }

    fun arr(): JSONArray {
        val a = JSONArray()
        i++; skip()
        if (i < s.length && s[i] == ']') { i++; return a }
        while (true) {
            skip()
            a.put(value())
            skip()
            if (i >= s.length) throw err("unclosed array")
            when (s[i]) {
                ',' -> i++
                ']' -> { i++; return a }
                else -> throw err("expected ',' or ']'")
            }
        }
    }

    fun string(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) throw err("unclosed string")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) throw err("bad escape")
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) throw err("bad \\u escape")
                            sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                        }
                        else -> throw err("bad escape \\$e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    fun number(): Any {
        val start = i
        if (s[i] == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
        val t = s.substring(start, i)
        if (t.none { it == '.' || it == 'e' || it == 'E' }) {
            t.toIntOrNull()?.let { return it }
            t.toLongOrNull()?.let { return it }
        }
        return t.toDoubleOrNull() ?: throw err("bad number '$t'")
    }
}
