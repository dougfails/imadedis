package dev.imadedis.i18n

import kotlin.concurrent.Volatile

import dev.imadedis.json.JSONObject

/**
 * Translations. Text lives in assets/i18n/<language>.json as {"key": "text"}; a text can have
 * {placeholders}, and a counted one is an object of plural forms ({"one": ..., "few": ...,
 * "many": ..., "other": ...}) picked by [pluralForm]. A key missing from a language falls back
 * to English, and a key missing from English shows as the key itself (the test catches those).
 *
 * Common Kotlin (shared module): the launcher, IMadeDis Web's server and
 * the desktop build share it. The web page loads the same files.
 */
object Tr {
    /** Languages offered, in menu order: code to the language's own name. */
    val LANGUAGES = linkedMapOf(
        "en" to "English", "es" to "Español", "pt-BR" to "Português (Brasil)", "de" to "Deutsch",
        "ru" to "Русский", "ja" to "日本語", "zh-CN" to "简体中文",
    )

    @Volatile var lang: String = "en"
        private set
    @Volatile private var table: Map<String, Any> = emptyMap()
    @Volatile private var english: Map<String, Any> = emptyMap()
    /** Until [init]: the source tree's assets (unit tests run in app/). */
    private var loader: (String) -> String? = { p -> dev.imadedis.io.File("src/main/assets/$p").takeIf { it.isFile }?.readText() }
    @Volatile private var ready = false

    /** `read` returns a language file's text (null if missing). */
    fun init(read: (String) -> String?) {
        loader = read
        english = load("en")
        ready = true
        use(lang)
    }

    private fun ensure() { if (!ready) init(loader) }

    fun use(code: String) {
        if (!ready) { ready = true; english = load("en") }
        val c = if (code in LANGUAGES) code else "en"
        table = if (c == "en") english else load(c)
        lang = c
    }

    /** The language for a device locale ("pt_BR", "zh_CN", "de_DE", ...): ours if we have it, else English. */
    fun forLocale(language: String, country: String): String {
        val l = language.lowercase()
        return when {
            l == "pt" -> "pt-BR"
            l == "zh" -> "zh-CN"
            l in LANGUAGES -> l
            else -> "en"
        }
    }

    private fun load(code: String): Map<String, Any> {
        val text = try { loader("i18n/$code.json") } catch (_: Exception) { null } ?: return emptyMap()
        val o = try { JSONObject(text) } catch (_: Exception) { return emptyMap() }
        val out = HashMap<String, Any>()
        for (k in o.keys()) {
            if (k.startsWith("_")) continue // _comment, _language
            val v = o.get(k)
            out[k] = if (v is JSONObject) v.keys().asSequence().associateWith { v.optString(it) } else v.toString()
        }
        return out
    }

    /** The text for `key` with {name} placeholders filled in. */
    fun t(key: String, vararg args: Pair<String, Any?>): String {
        ensure()
        val v = table[key] ?: english[key] ?: return key
        val s = if (v is Map<*, *>) (v["other"] ?: v.values.firstOrNull()).toString() else v as String
        return fill(s, args)
    }

    /** A counted text: the plural form for `n` in the current language; {n} is filled in too. */
    fun n(key: String, n: Long, vararg args: Pair<String, Any?>): String {
        ensure()
        val v = table[key] ?: english[key] ?: return key
        val s = if (v is Map<*, *>) {
            val form = pluralForm(if (table[key] != null) lang else "en", n)
            (v[form] ?: v["other"] ?: v.values.first()).toString()
        } else v as String
        return fill(s, arrayOf("n" to n, *args))
    }

    fun n(key: String, n: Int, vararg args: Pair<String, Any?>) = n(key, n.toLong(), *args)

    private fun fill(s: String, args: Array<out Pair<String, Any?>>): String {
        if (args.isEmpty() || !s.contains('{')) return s
        var out = s
        for ((k, v) in args) out = out.replace("{$k}", v?.toString() ?: "")
        return out
    }

    /** CLDR plural categories for integers, for the languages we have. */
    fun pluralForm(lang: String, n: Long): String {
        val a = kotlin.math.abs(n)
        return when (lang) {
            "ru" -> when {
                a % 10 == 1L && a % 100 != 11L -> "one"
                a % 10 in 2..4 && a % 100 !in 12..14 -> "few"
                else -> "many"
            }
            "ja", "zh-CN" -> "other"
            "pt-BR" -> if (a == 0L || a == 1L) "one" else "other"
            else -> if (a == 1L) "one" else "other"
        }
    }


    /** Every key a language file has (for the completeness test). */
    fun keysOf(code: String): Set<String> = load(code).keys

    fun raw(code: String, key: String): Any? = load(code)[key]

    /** A language's own name ("Deutsch"), from its file's "_language", or the code. */
    fun languageName(code: String): String = try {
        loader("i18n/$code.json")?.let { JSONObject(it).optString("_language", code) } ?: code
    } catch (_: Exception) { code }
}

/** Shorthand used across the app. */
fun tr(key: String, vararg args: Pair<String, Any?>) = Tr.t(key, *args)
fun trn(key: String, n: Int, vararg args: Pair<String, Any?>) = Tr.n(key, n, *args)
fun trn(key: String, n: Long, vararg args: Pair<String, Any?>) = Tr.n(key, n, *args)
