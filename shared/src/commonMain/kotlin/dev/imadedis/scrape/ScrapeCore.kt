package dev.imadedis.scrape

import dev.imadedis.i18n.tr

import dev.imadedis.library.Game
import dev.imadedis.library.Library
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import dev.imadedis.io.File
import dev.imadedis.io.Digest
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.io.sleepMs

/** What can be scraped, with ES-DE's downloaded_media folder, ScreenScraper media types and the libretro folder. */
enum class MediaKind(val folder: String, val ssTypes: List<String>, val libretro: String?, val defaultOn: Boolean) {
    COVERS("covers", listOf("box-2D"), "Named_Boxarts", true),
    BACKCOVERS("backcovers", listOf("box-2D-back"), null, false),
    BOX3D("3dboxes", listOf("box-3D"), null, false),
    TITLESCREENS("titlescreens", listOf("sstitle"), "Named_Titles", true),
    SCREENSHOTS("screenshots", listOf("ss"), "Named_Snaps", true),
    MARQUEES("marquees", listOf("wheel", "wheel-hd"), null, true),
    FANART("fanart", listOf("fanart"), null, false),
    VIDEOS("videos", listOf("video-normalized", "video"), null, false),
    MANUALS("manuals", listOf("manuel"), null, false),
    /** Photos of the real cart or disc (ScreenScraper "support"). Only fills games without a cart picture unless Replace is on. */
    PHYSICAL("physicalmedia", listOf("support-2D"), null, false);
    // physicalmedia is deliberately missing: that folder holds the Slot carts.

    val label: String get() = tr("media.$folder")

    companion object { fun byFolder(f: String) = values().firstOrNull { it.folder == f } }
}

object Regions {
    val choices = listOf("us", "eu", "jp", "wor", "uk", "fr", "de", "es", "it", "au", "br", "kr")
    /** A getter: the names follow the language. */
    val labels: Map<String, String> get() = choices.associateWith { tr("region.$it") }
    /** ES-DE's fallback: the chosen region, then world, USA, ScreenScraper's own, Europe, Japan. */
    fun order(pref: String) = listOf(pref, "wor", "us", "ss", "eu", "jp").distinct()
    val languages = listOf("en", "fr", "de", "es", "it", "pt", "ja")
}

data class ScrapeOptions(
    /** "libretro" (no account, art only) or "screenscraper". */
    val source: String = "libretro",
    val media: Set<MediaKind> = MediaKind.values().filter { it.defaultOn }.toSet(),
    val metadata: Boolean = true,
    val region: String = "us",
    val language: String = "en",
    /** Replace media and details that are already there. Off: only fill what is missing. */
    val overwrite: Boolean = false,
    /** Systems to scrape; empty = all. */
    val systems: Set<String> = emptySet(),
    /** Build Slot carts from the new art afterwards (IMadeDis Web's "Build carts"). */
    val buildCarts: Boolean = true,
    /** Console pictures from ScreenScraper for systems that have none (needs only the developer login). */
    val consoles: Boolean = false,
    /** "photo" or "illustration" (ScreenScraper's two console picture styles). */
    val consoleStyle: String = "photo",
) {
    fun toJson(): JSONObject = JSONObject().put("source", source).put("media", JSONArray(media.map { it.folder }))
        .put("metadata", metadata).put("region", region).put("language", language).put("overwrite", overwrite)
        .put("systems", JSONArray(systems.toList())).put("buildCarts", buildCarts)
        .put("consoles", consoles).put("consoleStyle", consoleStyle)

    companion object {
        val CONSOLE_STYLES = listOf("photo", "illustration")

        fun fromJson(o: JSONObject?): ScrapeOptions {
            if (o == null) return ScrapeOptions()
            val d = ScrapeOptions()
            val media = o.optJSONArray("media")?.let { a -> (0 until a.length()).mapNotNull { MediaKind.byFolder(a.optString(it)) }.toSet() } ?: d.media
            val systems = o.optJSONArray("systems")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.toSet() } ?: emptySet()
            return ScrapeOptions(
                source = o.optString("source", d.source).takeIf { it == "libretro" || it == "screenscraper" } ?: d.source,
                media = media, metadata = o.optBoolean("metadata", d.metadata),
                region = o.optString("region", d.region).takeIf { it in Regions.choices } ?: d.region,
                language = o.optString("language", d.language).takeIf { it in Regions.languages } ?: d.language,
                overwrite = o.optBoolean("overwrite", false), systems = systems, buildCarts = o.optBoolean("buildCarts", true),
                consoles = o.optBoolean("consoles", false),
                consoleStyle = o.optString("consoleStyle", "photo").takeIf { it in CONSOLE_STYLES } ?: "photo")
        }
    }
}

/** A ScreenScraper account's limits, from the "ssuser" block every reply carries. */
data class Quota(val requestsToday: Int, val maxPerDay: Int, val koToday: Int, val maxKoPerDay: Int, val maxPerMin: Int, val maxThreads: Int) {
    /** Leave a small margin rather than run into the wall. */
    val exhausted get() = (maxPerDay > 0 && requestsToday >= maxPerDay - 1) || (maxKoPerDay > 0 && koToday >= maxKoPerDay - 1)
}

/** One game's ScreenScraper answer, reduced to what we write. */
data class SsGame(val id: String, val fields: Map<String, String>, val media: Map<MediaKind, SsMedia>)
data class SsMedia(val url: String, val ext: String)

object ScreenScraperParse {
    /** Media smaller than this is a placeholder, not art. */
    const val MIN_MEDIA_BYTES = 4096L

    fun quota(root: JSONObject): Quota? {
        val u = root.optJSONObject("response")?.optJSONObject("ssuser") ?: return null
        fun n(k: String) = u.optString(k, "0").toIntOrNull() ?: 0
        return Quota(n("requeststoday"), n("maxrequestsperday"), n("requestskotoday"), n("maxrequestskoperday"),
            n("maxrequestspermin"), n("maxthreads"))
    }

    /** Pick by region order; entries without a region (videos, fan art) are taken as they come. */
    private fun byRegion(a: JSONArray?, order: List<String>, key: String = "region"): JSONObject? {
        if (a == null || a.length() == 0) return null
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        for (r in order) all.firstOrNull { it.optString(key) == r }?.let { return it }
        return all.firstOrNull { it.optString(key).isEmpty() } ?: all.first()
    }

    fun game(root: JSONObject, opts: ScrapeOptions): SsGame? {
        val j = root.optJSONObject("response")?.optJSONObject("jeu") ?: return null
        val order = Regions.order(opts.region)
        val langs = listOf(opts.language, "en").distinct()
        val f = LinkedHashMap<String, String>()
        byRegion(j.optJSONArray("noms"), order)?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["name"] = it }
        byRegion(j.optJSONArray("synopsis"), langs, "langue")?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["desc"] = it }
        byRegion(j.optJSONArray("dates"), order)?.optString("text")?.let { esdeDate(it) }?.let { f["releasedate"] = it }
        j.optJSONObject("developpeur")?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["developer"] = it }
        j.optJSONObject("editeur")?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["publisher"] = it }
        j.optJSONArray("genres")?.optJSONObject(0)?.optJSONArray("noms")?.let { byRegion(it, langs, "langue") }
            ?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["genre"] = it }
        j.optJSONObject("joueurs")?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { f["players"] = it }
        j.optJSONObject("note")?.optString("text")?.toDoubleOrNull()?.let { f["rating"] = esdeRating(it / 20.0) }

        val media = LinkedHashMap<MediaKind, SsMedia>()
        val all = j.optJSONArray("medias")
        for (kind in MediaKind.values()) {
            if (all == null) break
            for (type in kind.ssTypes) {
                // ScreenScraper sometimes lists a tiny placeholder (e.g. a 356-byte solid green PNG) for a
                // region: skip anything under 4 KB so the next region is used instead
                val ofType = JSONArray((0 until all.length()).mapNotNull { all.optJSONObject(it) }
                    .filter { it.optString("type") == type && (it.optString("size").toLongOrNull() ?: Long.MAX_VALUE) >= MIN_MEDIA_BYTES })
                val m = byRegion(ofType, order) ?: continue
                val url = m.optString("url").replace(" ", "%20")
                if (url.isEmpty()) continue
                media[kind] = SsMedia(url, m.optString("format").ifEmpty { if (kind == MediaKind.VIDEOS) "mp4" else "png" })
                break
            }
        }
        return SsGame(j.optString("id"), f, media)
    }

    /** "1998-03-14" or "1998" -> ES-DE's "19980314T000000". */
    fun esdeDate(s: String): String? {
        val m = Regex("""^(\d{4})(?:-(\d{2}))?(?:-(\d{2}))?""").find(s.trim()) ?: return null
        val (y, mo, d) = m.destructured
        return y + mo.ifEmpty { "01" } + d.ifEmpty { "01" } + "T000000"
    }

    fun esdeRating(r: Double): String {
        val c = kotlin.math.round(r.coerceIn(0.0, 1.0) * 100).toInt()
        return ("${c / 100}." + (c % 100).toString().padStart(2, '0')).trimEnd('0').trimEnd('.').ifEmpty { "0" }
    }
}

/** libretro-thumbnails: art by No-Intro name, no account. */
object Libretro {
    // thumbnails.libretro.com stopped listing its folders (seen 2026-12-06), so we use libretro's
    // official GitHub mirror: one repository per system, e.g. libretro-thumbnails/Sony_-_PlayStation_Portable.
    const val RAW = "https://raw.githubusercontent.com/libretro-thumbnails"
    const val API = "https://api.github.com/repos/libretro-thumbnails"

    fun repo(system: String) = system.replace(" ", "_")
    /** One request lists every file of a system (GitHub allows 60 an hour without an account). */
    fun treeUrl(system: String) = "$API/${repo(system)}/git/trees/master?recursive=1"
    fun fileUrl(system: String, folder: String, name: String, enc: (String) -> String) = "$RAW/${repo(system)}/master/$folder/${enc(name)}.png"

    /** Names (without .png) per folder, from a GitHub tree listing. `truncated` = GitHub cut the list short. */
    fun parseTree(json: String): Pair<Map<String, Set<String>>, Boolean> {
        val o = JSONObject(json)
        val out = HashMap<String, HashSet<String>>()
        val tree = o.optJSONArray("tree") ?: JSONArray()
        for (i in 0 until tree.length()) {
            val path = tree.optJSONObject(i)?.optString("path") ?: continue
            if (!path.endsWith(".png")) continue
            val slash = path.indexOf('/')
            if (slash < 0) continue
            out.getOrPut(path.substring(0, slash)) { HashSet() } += path.substring(slash + 1).removeSuffix(".png")
        }
        return out to o.optBoolean("truncated", false)
    }

    /** libretro replaces these characters with "_" in file names. */
    fun safeName(name: String) = name.replace(Regex("""[&*/:`<>?\\|"]"""), "_")

    /** Loose title for matching: no tags, no "# GBA" notes, lower case, letters and digits only. */
    fun normalize(s: String): String {
        var t = s.substringBefore(" # ")
        t = t.replace(Regex("""\([^)]*\)|\[[^]]*]"""), " ").replace("&", " and ").lowercase()
        return t.replace(Regex("[^a-z0-9]+"), "")
    }

    /** File names (without .png) from a directory listing page. */
    fun parseIndex(html: String): List<String> =
        Regex("""href="([^"]+)\.png"""").findAll(html).map { Url.decode(it.groupValues[1]) }
            .map { it.substringAfterLast('/') }.distinct().toList()

    private val regionTags = mapOf("us" to listOf("USA"), "eu" to listOf("Europe"), "jp" to listOf("Japan"), "wor" to listOf("World"),
        "uk" to listOf("UK", "Europe"), "fr" to listOf("France", "Europe"), "de" to listOf("Germany", "Europe"),
        "es" to listOf("Spain", "Europe"), "it" to listOf("Italy", "Europe"), "au" to listOf("Australia", "Europe"),
        "br" to listOf("Brazil", "USA"), "kr" to listOf("Korea", "Japan"))

    /**
     * The best libretro name for a ROM: the exact file name first, else the same title (from the
     * file name, then the gamelist name) in the preferred region, avoiding betas, demos and protos.
     */
    fun pick(stem: String, gameName: String?, index: Collection<String>, region: String): String? {
        val set = index as? Set<String> ?: index.toHashSet()
        safeName(stem).let { if (it in set) return it }
        val tags = regionTags[region].orEmpty() + listOf("World", "USA", "Europe")
        for (key in listOfNotNull(normalize(stem), gameName?.let { normalize(it) }).filter { it.length >= 2 }.distinct()) {
            val cands = index.filter { normalize(it) == key }
            if (cands.isEmpty()) continue
            return cands.minWithOrNull(compareBy<String>(
                { n -> tags.indexOfFirst { t -> Regex("""\([^)]*\b$t\b[^)]*\)""").containsMatchIn(n) }.let { if (it < 0) 99 else it } },
                { n -> if (Regex("""\((Beta|Proto|Demo|Sample|Kiosk|Pirate|Unl)[^)]*\)""", RegexOption.IGNORE_CASE).containsMatchIn(n)) 1 else 0 },
                { n -> n.length },
            ))
        }
        return null
    }
}

/** Spaces requests out: at most [perMinute] a minute (with a margin), never closer than [minGapMs]. */
class Pacer(private val minGapMs: Long = 400, private val clock: () -> Long = { currentTimeMillis() },
            private val sleep: (Long) -> Unit = { sleepMs(it) }) {
    @kotlin.concurrent.Volatile var perMinute = 0
    private var last: Long? = null
    fun gapMs(): Long = maxOf(minGapMs, if (perMinute > 0) (60_000L * 11 / 10) / perMinute else 0)
    private val lock = Lock()
    fun await() = lock.withLock {
        last?.let { l -> val wait = l + gapMs() - clock(); if (wait > 0) sleep(wait) }
        last = clock()
    }
}

object ScrapeFiles {
    /** ES-DE's media name for a game: the collapsed folder, a folder-as-file's full name, else the path without extension. */
    fun mediaKey(g: Game): String = g.collapsedFrom ?: if (g.file.isDirectory) g.id else Library.mediaKey(g.id)

    /**
     * The file's MD5, for files up to [maxBytes]: cartridges. Disc images are found by name and size
     * (as Fragile does) - reading a 700 MB PS1 image took tens of seconds on the RG SP.
     */
    /** A faster MD5 a build can supply (BaseOS / desktop: OpenSSL's libcrypto); null = the shared Kotlin one. */
    var fastMd5: ((File) -> String?)? = null

    fun md5(f: File, maxBytes: Long = 64L * 1024 * 1024): String? {
        if (!f.isFile || f.length() > maxBytes) return null
        fastMd5?.let { fast -> fast(f)?.let { return it } }
        return Digest.ofFile(Digest.md5(), f).hex()
    }

    /** The file to look up: the same-named file inside a folder-as-file, else the game's file. */
    fun romFile(g: Game): File {
        val f = g.file
        if (f.isDirectory) File(f, f.name).takeIf { it.isFile }?.let { return it }
        return f
    }
}

/** ScreenScraper's system list (systemesListe.php): each system's console picture. */
object SystemMedia {
    /**
     * ScreenScraper system id -> picture URL, in `style` ("photo" or "illustration"; the other is
     * the fallback), the region by [Regions.order], PNG first.
     */
    fun pictures(root: JSONObject, style: String, region: String): Map<Int, String> {
        val list = root.optJSONObject("response")?.optJSONArray("systemes") ?: return emptyMap()
        val styles = listOf(style) + ScrapeOptions.CONSOLE_STYLES.filter { it != style }
        val regions = Regions.order(region)
        val out = HashMap<Int, String>()
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            val id = s.optInt("id", -1).takeIf { it >= 0 } ?: continue
            val medias = s.optJSONArray("medias") ?: continue
            val all = (0 until medias.length()).mapNotNull { medias.optJSONObject(it) }
            pick@ for (st in styles) {
                val of = all.filter { it.optString("type") == st && it.optString("url").startsWith("http") }
                if (of.isEmpty()) continue
                val best = of.sortedWith(compareBy<JSONObject>(
                    { r -> regions.indexOf(r.optString("region")).let { if (it < 0) 99 else it } },
                    { r -> if (r.optString("format") == "png") 0 else 1 })).first()
                out[id] = best.optString("url")
                break@pick
            }
        }
        return out
    }
}

/** %XX in URLs: encode (spaces as %20) and decode (no "+" for space: libretro names keep their plus signs). */
object Url {
    fun encode(s: String): String {
        val sb = StringBuilder()
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xff
            if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '_'.code || c == '.'.code || c == '*'.code) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }
    fun decode(s: String): String {
        if (!s.contains('%')) return s
        val out = ArrayList<Byte>(); var i = 0
        while (i < s.length) {
            val hex = if (s[i] == '%' && i + 2 < s.length + 0 && i + 3 <= s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { out += hex.toByte(); i += 3 } else { s.substring(i, i + 1).encodeToByteArray().forEach { out += it }; i++ }
        }
        return out.toByteArray().decodeToString()
    }
}
