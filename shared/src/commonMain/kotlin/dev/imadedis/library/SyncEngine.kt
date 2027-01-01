package dev.imadedis.library

import dev.imadedis.io.sortedByKey

import dev.imadedis.io.Digest
import dev.imadedis.io.currentTimeMillis

import dev.imadedis.json.JSONObject
import dev.imadedis.io.File

/**
 * Sync between devices through a shared folder (Syncthing, a cloud drive's folder, anything that
 * copies files). Pure JVM, shared with the desktop build.
 *
 * Layout in the sync folder, all under `IMadeDis-sync/`:
 *   devices/<device id>.json   each device's full view: {"device": id, "name": ..., "items": {key: entry}}
 *   blobs/<sha1>.<ext>         pictures, PDFs and other files, named by their content (never change)
 *
 * Only the device itself writes its own file, so two devices never write the same file and sync
 * tools never make conflict copies. An entry is {"v": value or null (deleted), "t": changed at
 * (ms), "d": device that changed it}. Merging takes, per key, the entry with the latest time
 * (ties: the larger device id), the "last writer wins" rule, item by item.
 *
 * Locally, the last values this device synced are kept (`state`), so a sync can tell which
 * items the user changed here since (they get a fresh time) from ones that only arrived.
 */
class SyncEngine(private val folder: File, private val deviceId: String, private val deviceName: String,
                 private val now: () -> Long = { currentTimeMillis() }) {

    data class Entry(val v: String?, val t: Long, val d: String) {
        fun json(): JSONObject = JSONObject().put("v", v ?: JSONObject.NULL).put("t", t).put("d", d)
        fun beats(o: Entry?) = o == null || t > o.t || (t == o.t && d > o.d)

        companion object {
            fun of(o: JSONObject) = Entry(if (o.isNull("v")) null else o.optString("v"), o.optLong("t"), o.optString("d"))
        }
    }

    /** What a sync did: values to put into this device (key -> value or null), and counts. */
    data class Result(val apply: Map<String, String?>, val sent: Int, val received: Int, val devices: Int,
                      val merged: Map<String, Entry>)

    val root get() = File(folder, "IMadeDis-sync")
    private val devicesDir get() = File(root, "devices")
    val blobsDir get() = File(root, "blobs")

    /** Every other device's file, read leniently (a half-copied file is skipped this time). */
    fun others(): List<Pair<String, Map<String, Entry>>> =
        devicesDir.listFiles()?.filter { it.isFile && it.name.endsWith(".json") && it.nameWithoutExtension != deviceId && !it.name.startsWith(".") }
            ?.mapNotNull { f -> read(f)?.let { f.nameWithoutExtension to it } }.orEmpty()

    private fun read(f: File): Map<String, Entry>? = try {
        val items = JSONObject(f.readText()).optJSONObject("items") ?: JSONObject()
        items.keys().asSequence().associateWith { Entry.of(items.getJSONObject(it)) }
    } catch (_: Exception) { null }

    /** This device's own file in the folder (what it published last time). */
    fun mine(): Map<String, Entry> = File(devicesDir, "$deviceId.json").let { if (it.isFile) read(it).orEmpty() else emptyMap() }

    /**
     * One sync. `local`: the current value of every syncable item on this device (null =
     * absent). `state`: the entries this device ended its last sync with. `apply` puts the
     * arrived values into this device and returns the keys it could not apply yet (e.g. a
     * picture not copied over yet): those are tried again next time. Writes this device's file;
     * save `Result.merged` as the next `state`.
     */
    fun sync(local: Map<String, String?>, state: Map<String, Entry>,
             apply: (Map<String, String?>) -> Set<String> = { emptySet() }): Result {
        val others = others()
        // A device joining others for the first time (new, or reinstalled) must not overwrite
        // what they changed meanwhile with values it merely had: its values count as very old.
        val t = if (state.isEmpty() && others.isNotEmpty()) 1L else now()
        // 1. this device's changes since last time get a fresh time
        val mineNow = HashMap<String, Entry>(state)
        var sent = 0
        for (k in (local.keys + state.keys)) {
            val v = local[k]
            val last = state[k]
            if (last == null && v == null) continue
            if (last == null || last.v != v) { mineNow[k] = Entry(v, t, deviceId); sent++ }
        }
        // 2. merge with every other device: newest entry per key wins
        val merged = HashMap(mineNow)
        for ((_, items) in others) for ((k, e) in items) if (e.beats(merged[k])) merged[k] = e
        // 3. winners whose value differs from this device's (this device's own entries already
        //    match its values after step 1, so any difference came from elsewhere)
        val arrived = LinkedHashMap<String, String?>()
        for ((k, e) in merged) if (e.v != local[k]) arrived[k] = e.v
        val failed = if (arrived.isEmpty()) emptySet() else apply(arrived)
        // not applied: remember this device's value as old and losing, so it is neither sent as
        // a change next time nor kept from being applied again
        val state2 = HashMap(merged)
        for (k in failed) state2[k] = Entry(local[k], 0L, deviceId)
        // 4. publish this device's view (what it has, plus the winners it is still waiting for)
        write(merged)
        return Result(arrived.filterKeys { it !in failed }, sent, arrived.size - failed.size, others.size, state2)
    }

    private fun write(items: Map<String, Entry>) {
        devicesDir.mkdirs()
        val o = JSONObject().put("device", deviceId).put("name", deviceName).put("written", now())
        val all = JSONObject(); for ((k, e) in items.sortedByKey()) all.put(k, e.json())
        o.put("items", all)
        val f = File(devicesDir, "$deviceId.json")
        val tmp = File(devicesDir, ".$deviceId.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
    }

    // ------------------------------------------------------------------ blobs
    /** Puts a file into the folder's blob store (once); returns its name ("<sha1>.<ext>"). */
    fun putBlob(file: File): String {
        val name = sha1(file) + (file.extension.takeIf { it.isNotEmpty() }?.let { ".${it.lowercase()}" } ?: "")
        val target = File(blobsDir, name)
        if (!target.isFile) {
            blobsDir.mkdirs()
            val tmp = File(blobsDir, ".$name.tmp")
            file.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        }
        return name
    }

    /** A blob, if it has arrived in this device's copy of the folder yet (and is complete). */
    fun blob(name: String): File? {
        if (!Regex("^[0-9a-f]{40}(\\.[a-z0-9]{1,5})?$").matches(name)) return null
        val f = File(blobsDir, name).takeIf { it.isFile } ?: return null
        return f.takeIf { sha1(it) == name.substringBefore('.') }
    }

    companion object {
        fun sha1(f: File): String {
            return Digest.ofFile(Digest.sha1(), f).hex()
        }

        fun stateToJson(state: Map<String, Entry>): JSONObject = JSONObject().also { o -> for ((k, e) in state) o.put(k, e.json()) }
        fun stateFromJson(o: JSONObject?): Map<String, Entry> =
            o?.keys()?.asSequence()?.associateWith { Entry.of(o.getJSONObject(it)) }.orEmpty()
    }
}
