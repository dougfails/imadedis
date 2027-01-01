package dev.imadedis.launcher

import dev.imadedis.io.ChaChaPoly
import dev.imadedis.io.File
import dev.imadedis.io.Hkdf
import dev.imadedis.io.Lock
import dev.imadedis.io.Sha256
import dev.imadedis.io.X25519
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.io.secureRandomBytes
import dev.imadedis.io.withLock
import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import kotlin.concurrent.Volatile

/**
 * Built-in sync: IMadeDis on two devices syncing directly over the network, no Syncthing or cloud
 * folder. The merging is the folder sync's ([Sync], [dev.imadedis.library.SyncEngine]) unchanged:
 * each device keeps a private copy of a sync folder (`stateDir`/link) and the network only copies
 * the per-device files and the pictures between the two copies.
 *
 * Pairing (once per pair of devices): the devices exchange fresh X25519 keys, the one that starts
 * sending only a hash of its key first (so nobody in between can try keys until the codes match),
 * and both screens show the same 6-digit code; each user confirms it on their own device. The
 * shared secret gives the pair's key. Afterwards every request and reply is sealed with it
 * (ChaCha20-Poly1305; a reply is bound to its request), so nothing can be read or changed on the
 * way and only paired devices are answered. "Forget" deletes the key.
 *
 * A sync with a peer (started by either side, both running IMadeDis):
 *  1. ask the peer what its copy holds (device files with their write times, pictures) - it first
 *     syncs against its copy, so its own file carries the changes made there since;
 *  2. take the device files that are newer there and the pictures missing here;
 *  3. sync here against the copy (applies the others' changes, writes this device's file);
 *  4. give the peer the device files that are newer here and the pictures it lacks;
 *  5. tell it to sync against its copy.
 * Files of third devices travel too, so a change can hop A -> B -> C.
 */
class LinkSync(
    private val sync: Sync,
    private val stateDir: File,
    private val transport: Transport,
) {
    /** One request to a peer at `address` ("host:port"); the reply's body, or an exception. */
    fun interface Transport { fun post(address: String, op: String, from: String, body: ByteArray): ByteArray }

    class LinkError(val code: Int, message: String) : Exception(message)

    class Peer(val id: String, var name: String, val key: ByteArray, var address: String?, var lastSync: Long)

    /** A pairing waiting for this device's user to compare codes. */
    class Pending(val peerId: String, val peerName: String, val code: String, internal val key: ByteArray, val address: String?)

    val deviceId: String get() = sync.deviceId
    val deviceName: String get() = sync.deviceName
    private val mirror get() = File(stateDir, "link")
    private val peersFile get() = File(stateDir, "link_peers.json")
    private val lock = Lock()

    // ------------------------------------------------------------------ paired devices
    fun peers(): List<Peer> = lock.withLock { loadPeers() }

    private fun loadPeers(): List<Peer> {
        val a = IMadeDisData.readJson(peersFile).optJSONArray("peers") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val key = unhex(o.optString("key")) ?: return@mapNotNull null
            Peer(o.optString("id"), o.optString("name"), key, o.optString("address").ifEmpty { null }, o.optLong("lastSync"))
        }.filter { it.id.isNotEmpty() && it.key.size == 32 }
    }

    private fun savePeers(list: List<Peer>) {
        stateDir.mkdirs()
        IMadeDisData.writeJson(peersFile, JSONObject().put("peers", JSONArray().also { a ->
            for (p in list) a.put(JSONObject().put("id", p.id).put("name", p.name).put("key", hex(p.key))
                .put("address", p.address ?: "").put("lastSync", p.lastSync))
        }))
    }

    private fun updatePeer(id: String, f: (Peer) -> Unit) = lock.withLock {
        val l = loadPeers(); l.firstOrNull { it.id == id }?.let { f(it); savePeers(l) }
    }

    fun forget(id: String) = lock.withLock { savePeers(loadPeers().filter { it.id != id }) }

    /** This device's user confirmed the codes match: the pair is kept. */
    fun accept(p: Pending) = lock.withLock {
        savePeers(loadPeers().filter { it.id != p.peerId } + Peer(p.peerId, p.peerName, p.key, p.address, 0))
        if (incoming === p) incoming = null
    }

    fun reject(p: Pending) { if (incoming === p) incoming = null }

    // ------------------------------------------------------------------ pairing
    /** While true (the pairing page shows), other devices may start pairing with this one. */
    @Volatile var pairingOpen = false
        set(v) { field = v; if (!v) responder = null }
    /** A pairing another device started, waiting for this user's confirmation (the UI shows its code). */
    @Volatile var incoming: Pending? = null; private set

    private class Responder(val peerId: String, val peerName: String, val commit: ByteArray, val secret: ByteArray, val pub: ByteArray, val at: Long)
    @Volatile private var responder: Responder? = null

    /** Starts pairing with the device at `address`; returns the code to compare (blocks on the network). */
    fun pair(address: String): Pending {
        val secret = X25519.newSecret(); val pub = X25519.publicKey(secret)
        val r1 = JSONObject(transport.post(address, "hello1", deviceId,
            JSONObject().put("id", deviceId).put("name", deviceName).put("commit", hex(Sha256.of(pub))).toString().encodeToByteArray()).decodeToString())
        val peerId = r1.optString("id"); val peerName = r1.optString("name")
        val peerPub = unhex(r1.optString("pub"))?.takeIf { it.size == 32 } ?: throw LinkError(400, "bad reply")
        if (peerId.isEmpty() || peerId == deviceId) throw LinkError(400, "bad reply")
        transport.post(address, "hello2", deviceId, JSONObject().put("id", deviceId).put("pub", hex(pub)).toString().encodeToByteArray())
        val (key, code) = derive(X25519.scalarMult(secret, peerPub), deviceId, pub, peerId, peerPub)
        return Pending(peerId, peerName, code, key, address)
    }

    /** The pair's key and the code both screens show, from the shared secret and both sides' ids and keys. */
    private fun derive(shared: ByteArray, idA: String, pubA: ByteArray, idB: String, pubB: ByteArray): Pair<ByteArray, String> {
        if (shared.all { it == 0.toByte() }) throw LinkError(400, "bad key")
        val (first, second) = if (idA < idB) (idA to pubA) to (idB to pubB) else (idB to pubB) to (idA to pubA)
        val transcript = (first.first + "|" + second.first + "|").encodeToByteArray() + first.second + second.second
        val salt = "IMadeDis link v1".encodeToByteArray()
        val key = Hkdf.sha256(shared, salt, "key|".encodeToByteArray() + transcript, 32)
        val c = Hkdf.sha256(shared, salt, "code|".encodeToByteArray() + transcript, 4)
        val n = ((c[0].toLong() and 0xff) shl 24 or ((c[1].toLong() and 0xff) shl 16) or ((c[2].toLong() and 0xff) shl 8) or (c[3].toLong() and 0xff)) % 1_000_000
        return key to n.toString().padStart(6, '0')
    }

    // ------------------------------------------------------------------ serving a peer
    /** Ids of sealed requests seen lately: the same request sent again is refused. */
    private val seen = ArrayDeque<String>()
    private val seenSet = HashSet<String>()

    /** Called by the platform's small server for each request; the reply body. Throws [LinkError]. */
    fun handle(op: String, from: String, body: ByteArray, remote: String?): ByteArray {
        when (op) {
            "hello1" -> {
                if (!pairingOpen) throw LinkError(403, "not pairing")
                val o = JSONObject(body.decodeToString())
                val commit = unhex(o.optString("commit"))?.takeIf { it.size == 32 } ?: throw LinkError(400, "bad request")
                val id = o.optString("id").takeIf { it.isNotEmpty() && it != deviceId } ?: throw LinkError(400, "bad request")
                val secret = X25519.newSecret(); val pub = X25519.publicKey(secret)
                responder = Responder(id, o.optString("name").take(60), commit, secret, pub, currentTimeMillis())
                return JSONObject().put("id", deviceId).put("name", deviceName).put("pub", hex(pub)).toString().encodeToByteArray()
            }
            "hello2" -> {
                val r = responder ?: throw LinkError(403, "not pairing")
                val o = JSONObject(body.decodeToString())
                val pub = unhex(o.optString("pub"))?.takeIf { it.size == 32 } ?: throw LinkError(400, "bad request")
                // the key must be the one promised in hello1, and soon after it
                if (o.optString("id") != r.peerId || !Sha256.of(pub).contentEquals(r.commit) || currentTimeMillis() - r.at > 60_000) {
                    responder = null; throw LinkError(403, "pairing failed")
                }
                responder = null
                val (key, code) = derive(X25519.scalarMult(r.secret, pub), deviceId, r.pub, r.peerId, pub)
                incoming = Pending(r.peerId, r.peerName, code, key, remote)
                return "{}".encodeToByteArray()
            }
        }
        val peer = peers().firstOrNull { it.id == from } ?: throw LinkError(403, "not paired")
        val (nonce, req) = open(peer.key, op, from, body)
        val head = req.first
        // a request seen before is refused (a copy sent again by someone listening)
        val rid = head.optString("r")
        lock.withLock {
            if (rid.isEmpty() || !seenSet.add(rid)) throw LinkError(403, "repeated request")
            seen.addLast(rid); if (seen.size > 2048) seenSet.remove(seen.removeFirst())
        }
        if (remote != null && peer.address?.substringBefore(':') != remote.substringBefore(':'))
            updatePeer(peer.id) { it.address = remote.substringBefore(':') + ":" + (head.optInt("port").takeIf { p -> p > 0 } ?: PORT) }
        val (outHead, outRaw) = serve(op, head, req.second)
        return seal(peer.key, nonce, outHead, outRaw)
    }

    private fun serve(op: String, head: JSONObject, raw: ByteArray): Pair<JSONObject, ByteArray> { return when (op) {
        "ping" -> JSONObject().put("name", deviceName) to ByteArray(0)
        "inventory" -> {
            // first bring this device's own file up to date (changes made since its last sync), so the asker gets them
            mirror.mkdirs()
            val r = sync.syncFolder(mirror, "link_state.json")
            if (r.ok && r.received > 0) onApplied?.invoke()
            inventory() to ByteArray(0)
        }
        "get" -> {
            val f = pathFile(head.optString("path")) ?: throw LinkError(400, "bad path")
            if (!f.isFile) throw LinkError(404, "no such file")
            JSONObject() to f.readBytes()
        }
        "put" -> {
            val path = head.optString("path")
            val f = pathFile(path) ?: throw LinkError(400, "bad path")
            if (path.startsWith("devices/")) {
                // a device file only replaces an older one (a copy of an old file can't take things back)
                val incomingWritten = try { JSONObject(raw.decodeToString()).optLong("written") } catch (_: Exception) { throw LinkError(400, "bad file") }
                if (written(f) > incomingWritten) return JSONObject().put("kept", true) to ByteArray(0)
                if (path == "devices/$deviceId.json") return JSONObject().put("kept", true) to ByteArray(0) // ours is ours
            } else if (!blobMatches(path, raw)) throw LinkError(400, "picture does not match its name")
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile!!, ".${f.name}.tmp"); tmp.writeBytes(raw)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            JSONObject() to ByteArray(0)
        }
        "done" -> { afterPeerSync?.invoke(); JSONObject() to ByteArray(0) }
        else -> throw LinkError(404, "unknown request")
    } }

    /** The private copy of the sync folder (the app's afterPeerSync syncs against it). */
    val folder: File get() = mirror.also { it.mkdirs() }

    /** Set by the app: things were applied here while answering a peer (reload what shows). */
    @Volatile var onApplied: (() -> Unit)? = null

    /** Set by the app: run a sync against the copy now (a peer just gave it new files), off the request thread. */
    @Volatile var afterPeerSync: (() -> Unit)? = null

    // ------------------------------------------------------------------ syncing with a peer
    class Report(val ok: Boolean, val message: String, val got: Int = 0, val gave: Int = 0, val applied: Int = 0)

    /** One full sync with a paired peer (blocks; off the main thread). */
    fun syncWith(peer: Peer, address0: String? = null): Report {
        val address = address0 ?: peer.address ?: return Report(false, "no-address")
        return syncAt(peer, address)
    }

    private fun syncAt(peer: Peer, address: String): Report = try {
        val inv = request(peer, address, "inventory").first
        val theirs = inv.optJSONObject("devices") ?: JSONObject()
        val theirBlobs = inv.optJSONArray("blobs")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        val devDir = File(mirror, "IMadeDis-sync/devices"); val blobDir = File(mirror, "IMadeDis-sync/blobs")
        var got = 0; var gave = 0
        for (name in theirs.keys()) {
            if (name == "$deviceId.json" || !DEVICE_FILE.matches(name)) continue
            if (theirs.optLong(name) > written(File(devDir, name))) { store("devices/$name", request(peer, address, "get", JSONObject().put("path", "devices/$name")).second); got++ }
        }
        for (b in theirBlobs) if (BLOB.matches(b) && !File(blobDir, b).isFile) {
            val data = request(peer, address, "get", JSONObject().put("path", "blobs/$b")).second
            if (blobMatches("blobs/$b", data)) { store("blobs/$b", data); got++ }
        }
        mirror.mkdirs()
        val r = sync.syncFolder(mirror, "link_state.json")
        if (!r.ok) Report(false, r.message, got)
        else {
            for (f in devDir.listFiles().orEmpty()) {
                if (!DEVICE_FILE.matches(f.name)) continue
                if (written(f) > theirs.optLong(f.name, 0)) { request(peer, address, "put", JSONObject().put("path", "devices/${f.name}"), f.readBytes()); gave++ }
            }
            for (f in blobDir.listFiles().orEmpty()) if (BLOB.matches(f.name) && f.name !in theirBlobs) {
                request(peer, address, "put", JSONObject().put("path", "blobs/${f.name}"), f.readBytes()); gave++
            }
            request(peer, address, "done")
            updatePeer(peer.id) { it.lastSync = currentTimeMillis(); it.address = address }
            Report(true, "ok", got, gave, r.received)
        }
    } catch (e: LinkError) { Report(false, if (e.code == 403) "not-paired" else e.message ?: "error") }
    catch (e: ChaChaPoly.BadMessage) { Report(false, "not-paired") }
    catch (e: Exception) { Report(false, e.message ?: e::class.simpleName ?: "error") }

    /** Whether a paired peer answers at `address` (and knows this device). */
    fun ping(peer: Peer, address: String): Boolean = try { request(peer, address, "ping"); true } catch (_: Exception) { false }

    /** Our own port, sent along so a peer can reach us back at the address the request came from. */
    var port = PORT

    private fun request(peer: Peer, address: String, op: String, head: JSONObject = JSONObject(), raw: ByteArray = ByteArray(0)): Pair<JSONObject, ByteArray> {
        head.put("r", hex(secureRandomBytes(12))).put("port", port)
        val nonce = secureRandomBytes(12)
        val body = nonce + ChaChaPoly.seal(peer.key, nonce, frame(head, raw), aad(op, deviceId))
        val reply = transport.post(address, op, deviceId, body)
        if (reply.size < 12) throw LinkError(400, "bad reply")
        val rn = reply.copyOf(12)
        val plain = ChaChaPoly.open(peer.key, rn, reply.copyOfRange(12, reply.size), replyAad(nonce))
        return unframe(plain)
    }

    private fun open(key: ByteArray, op: String, from: String, body: ByteArray): Pair<ByteArray, Pair<JSONObject, ByteArray>> {
        if (body.size < 12 + 16) throw LinkError(400, "bad request")
        val nonce = body.copyOf(12)
        val plain = try { ChaChaPoly.open(key, nonce, body.copyOfRange(12, body.size), aad(op, from)) } catch (_: ChaChaPoly.BadMessage) { throw LinkError(403, "not paired") }
        return nonce to unframe(plain)
    }

    private fun seal(key: ByteArray, reqNonce: ByteArray, head: JSONObject, raw: ByteArray): ByteArray {
        val n = secureRandomBytes(12)
        return n + ChaChaPoly.seal(key, n, frame(head, raw), replyAad(reqNonce))
    }

    private fun aad(op: String, from: String) = "IMD1|$op|$from".encodeToByteArray()
    private fun replyAad(reqNonce: ByteArray) = "IMD1r|".encodeToByteArray() + reqNonce

    private fun frame(head: JSONObject, raw: ByteArray): ByteArray {
        val h = head.toString().encodeToByteArray()
        return byteArrayOf((h.size ushr 24).toByte(), (h.size ushr 16).toByte(), (h.size ushr 8).toByte(), h.size.toByte()) + h + raw
    }
    private fun unframe(b: ByteArray): Pair<JSONObject, ByteArray> {
        if (b.size < 4) throw LinkError(400, "bad message")
        val n = ((b[0].toInt() and 0xff) shl 24) or ((b[1].toInt() and 0xff) shl 16) or ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
        if (n < 0 || 4 + n > b.size) throw LinkError(400, "bad message")
        return JSONObject(b.copyOfRange(4, 4 + n).decodeToString()) to b.copyOfRange(4 + n, b.size)
    }

    // ------------------------------------------------------------------ the copy of the folder
    private fun inventory(): JSONObject {
        val devices = JSONObject()
        File(mirror, "IMadeDis-sync/devices").listFiles()?.filter { DEVICE_FILE.matches(it.name) }?.forEach { devices.put(it.name, written(it)) }
        val blobs = JSONArray()
        File(mirror, "IMadeDis-sync/blobs").listFiles()?.filter { BLOB.matches(it.name) }?.forEach { blobs.put(it.name) }
        return JSONObject().put("devices", devices).put("blobs", blobs)
    }

    private fun pathFile(path: String): File? = when {
        path.startsWith("devices/") && DEVICE_FILE.matches(path.removePrefix("devices/")) -> File(mirror, "IMadeDis-sync/$path")
        path.startsWith("blobs/") && BLOB.matches(path.removePrefix("blobs/")) -> File(mirror, "IMadeDis-sync/$path")
        else -> null
    }

    private fun store(path: String, data: ByteArray) {
        val f = pathFile(path) ?: return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile!!, ".${f.name}.tmp"); tmp.writeBytes(data)
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
    }

    private fun written(f: File): Long = if (!f.isFile) 0 else try { JSONObject(f.readText()).optLong("written") } catch (_: Exception) { 0 }

    /** Pictures are named by their SHA-1: one that doesn't match its name is refused. */
    private fun blobMatches(path: String, data: ByteArray): Boolean {
        val name = path.removePrefix("blobs/").substringBefore('.')
        val d = dev.imadedis.io.Digest.sha1(); d.update(data)
        return d.hex() == name
    }

    companion object {
        const val PORT = 8124
        private val DEVICE_FILE = Regex("^[0-9a-f]{12}\\.json$")
        private val BLOB = Regex("^[0-9a-f]{40}(\\.[a-z0-9]{1,5})?$")
        fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        fun unhex(s: String): ByteArray? = if (s.length % 2 != 0 || !s.all { it.isDigit() || it in 'a'..'f' }) null
            else ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
