package dev.imadedis.launcher

import dev.imadedis.io.Ed25519
import dev.imadedis.io.File
import dev.imadedis.io.Sha256
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import dev.imadedis.scrape.Http

/**
 * The in-app updater's shared half: which release to offer, and whether a downloaded file is the
 * one the project published. Each build does its own installing (Android: the package installer;
 * AppImage: swap the file and start again; RG SP: unpack onto the card and start again).
 *
 * Releases come from GitHub's list for the public repository (no account; GitHub allows 60 such
 * requests an hour per address, and IMadeDis asks at most once a day unless the user asks).
 * Each release carries SHA256SUMS.txt and SHA256SUMS.txt.sig, an Ed25519 signature of it made with
 * the project's update key (tools/sign-release.sh); a file is installed only when its SHA-256 is
 * in a list whose signature checks out against the public key built into IMadeDis. Android also
 * insists the APK is signed with the same key as the installed app.
 *
 * Settings (settings.json, not synced): updateCheck "auto" | "manual" (missing = not asked yet),
 * updateChannel "stable" | "experimental" (missing = experimental while the version is below 1.0),
 * updateSkip (a version the user skipped), updateLastCheck (ms).
 */
object Updates {
    const val REPO = "dougfails/imadedis"
    const val PAGE = "https://github.com/$REPO/releases"
    /** Tests point this at a stand-in server (IMADEDIS_UPDATE_URL). */
    var apiUrl = "https://api.github.com/repos/$REPO/releases?per_page=30"

    const val SUMS = "SHA256SUMS.txt"
    const val SIG = "SHA256SUMS.txt.sig"

    const val KEY_CHECK = "updateCheck"
    const val KEY_CHANNEL = "updateChannel"
    const val KEY_SKIP = "updateSkip"
    const val KEY_LAST = "updateLastCheck"
    const val AUTO = "auto"
    const val MANUAL = "manual"
    const val STABLE = "stable"
    const val EXPERIMENTAL = "experimental"
    /** An automatic check at most this often. */
    const val EVERY_MS = 20L * 3600 * 1000

    class Asset(val name: String, val url: String, val size: Long)
    class Release(val tag: String, val version: String, val name: String, val notes: String, val prerelease: Boolean,
                  val page: String, val assets: List<Asset>) {
        fun asset(name: String) = assets.firstOrNull { it.name == name }
    }

    /** GitHub's release list (drafts left out). */
    fun parse(json: String): List<Release> {
        val arr = JSONArray(json)
        val out = ArrayList<Release>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft", false)) continue
            val tag = o.optString("tag_name", "")
            if (tag.isEmpty()) continue
            val assets = o.optJSONArray("assets")?.let { a ->
                (0 until a.length()).mapNotNull { j -> a.optJSONObject(j)?.let { Asset(it.optString("name"), it.optString("browser_download_url"), it.optLong("size", 0)) } }
            }.orEmpty()
            out += Release(tag, tag.removePrefix("v"), o.optString("name", tag).ifEmpty { tag }, o.optString("body", ""),
                o.optBoolean("prerelease", false), o.optString("html_url", PAGE), assets)
        }
        return out
    }

    /**
     * Version order: numbers part by part (0.10.0 > 0.9.2), and a version with a suffix ("0.2.0-beta.1")
     * before the same numbers without one.
     */
    fun compare(a: String, b: String): Int {
        fun split(v: String): Pair<List<Int>, String> {
            val core = v.removePrefix("v").substringBefore('-').substringBefore('+')
            return core.split('.').map { it.toIntOrNull() ?: 0 } to v.substringAfter('-', "")
        }
        val (na, sa) = split(a); val (nb, sb) = split(b)
        for (i in 0 until maxOf(na.size, nb.size)) {
            val d = (na.getOrElse(i) { 0 }).compareTo(nb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return when {
            sa == sb -> 0
            sa.isEmpty() -> 1
            sb.isEmpty() -> -1
            else -> sa.compareTo(sb)
        }
    }

    fun channel(settings: JSONObject, current: String): String =
        settings.optString(KEY_CHANNEL, "").ifEmpty { if (compare(current, "1.0.0") < 0) EXPERIMENTAL else STABLE }

    /** The newest release above `current` on the channel that has a file for this build. */
    fun newest(releases: List<Release>, current: String, channel: String, assetFor: (Release) -> Asset?): Pair<Release, Asset>? =
        releases.asSequence()
            .filter { channel == EXPERIMENTAL || !it.prerelease }
            .filter { compare(it.version, current) > 0 }
            .mapNotNull { r -> assetFor(r)?.let { r to it } }
            .maxWithOrNull { x, y -> compare(x.first.version, y.first.version) }

    /** Whether an automatic check is due (the user chose automatic, and the last one was a while ago). */
    fun due(settings: JSONObject, now: Long = currentTimeMillis()): Boolean =
        settings.optString(KEY_CHECK, "") == AUTO && now - settings.optLong(KEY_LAST, 0L) >= EVERY_MS

    /** Whether the one-time question should be asked. */
    fun notAsked(settings: JSONObject) = settings.optString(KEY_CHECK, "").isEmpty()

    class Found(val release: Release, val asset: Asset)
    class Checked(val found: Found?, val error: String?)

    /** Asks GitHub; `assetFor` picks this build's file from a release. Records the time of the check. */
    fun check(http: Http, data: IMadeDisData, current: String, assetFor: (Release) -> Asset?): Checked {
        val settings = try { data.settings() } catch (e: Exception) { JSONObject() }
        return try {
            val r = http.get(apiUrl)
            data.updateSettings { it.put(KEY_LAST, currentTimeMillis()) }
            if (r.code != 200) return Checked(null, "GitHub answered ${r.code}")
            val best = newest(parse(r.text), current, channel(settings, current), assetFor)
            Checked(best?.let { Found(it.first, it.second) }, null)
        } catch (e: Exception) {
            Checked(null, e.message ?: e::class.simpleName)
        }
    }

    /** A skipped version is not offered by the automatic check (asking from About still shows it). */
    fun skipped(settings: JSONObject, version: String) = settings.optString(KEY_SKIP, "") == version

    // ---- checking what was downloaded ----

    /** SHA256SUMS.txt's lines ("<hex>  <name>", sha256sum's format) as name -> hex. */
    fun parseSums(text: String): Map<String, String> = text.lines().mapNotNull { l ->
        val m = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""").find(l.trim()) ?: return@mapNotNull null
        m.groupValues[2].trim() to m.groupValues[1].lowercase()
    }.toMap()

    fun hex(s: String): ByteArray? {
        if (s.length % 2 != 0 || s.any { it !in "0123456789abcdefABCDEF" }) return null
        return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** The checksum list, when its signature is the update key's; null otherwise. */
    fun signedSums(sums: ByteArray, sig: ByteArray, keyHex: String): Map<String, String>? {
        val key = hex(keyHex)?.takeIf { it.size == 32 } ?: return null
        if (!Ed25519.verify(key, sums, sig)) return null
        return parseSums(sums.decodeToString())
    }

    fun sha256Hex(f: File): String {
        val d = Sha256()
        // whole-file read is fine for the sizes involved (APK ~7 MB, AppImage ~25 MB, RG SP zip ~30 MB)
        d.update(f.readBytes())
        return d.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    class Download(val file: File?, val error: String?)

    /**
     * Downloads `found`'s file into `dir` and checks it against the signed checksum list.
     * `keyHex` empty (no update key built in): refused. `requireSignature` false (Android, whose
     * installer checks the APK's own signature): the checksum is still checked when a signed list exists.
     */
    fun download(http: Http, found: Found, dir: File, keyHex: String, requireSignature: Boolean = true): Download {
        dir.mkdirs()
        val r = found.release
        val sumsAsset = r.asset(SUMS); val sigAsset = r.asset(SIG)
        var sums: Map<String, String>? = null
        if (sumsAsset != null && sigAsset != null && keyHex.isNotEmpty()) {
            val s = http.get(sumsAsset.url); val g = http.get(sigAsset.url)
            if (s.code == 200 && g.code == 200) sums = signedSums(s.body, g.body, keyHex)
            if (sums == null) return Download(null, "the release's checksum list isn't signed with IMadeDis's update key")
        } else if (requireSignature) {
            return Download(null, if (keyHex.isEmpty()) "this build has no update key" else "the release has no signed checksum list")
        }
        val f = File(dir, found.asset.name)
        val code = http.download(found.asset.url, f)
        if (code != 200) { f.delete(); return Download(null, "download failed (HTTP $code)") }
        if (sums != null) {
            val want = sums[found.asset.name]
            if (want == null || want != sha256Hex(f)) { f.delete(); return Download(null, "the downloaded file doesn't match the signed checksum") }
        }
        return Download(f, null)
    }

    /** The first lines of the release notes, for a dialog (Markdown markers dropped). */
    fun shortNotes(notes: String, maxLines: Int = 6): String = notes.lines()
        .map { it.trim().removePrefix("#").removePrefix("#").removePrefix("#").trim().replace("**", "").replace("`", "") }
        .filter { it.isNotEmpty() && !it.startsWith("|") && !it.startsWith("---") }
        .take(maxLines).joinToString("\n")
}
