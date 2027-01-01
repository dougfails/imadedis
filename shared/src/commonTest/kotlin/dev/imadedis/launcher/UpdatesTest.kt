package dev.imadedis.launcher

import dev.imadedis.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun versionOrder() {
        assertTrue(Updates.compare("0.2.0", "0.1.0") > 0)
        assertTrue(Updates.compare("v0.10.0", "0.9.9") > 0)
        assertTrue(Updates.compare("0.2.0-beta.1", "0.2.0") < 0)
        assertTrue(Updates.compare("0.2.0-beta.2", "0.2.0-beta.1") > 0)
        assertEquals(0, Updates.compare("v1.0", "1.0.0"))
    }

    private val json = """[
      {"tag_name":"v0.3.0","name":"draft","draft":true,"prerelease":false,"assets":[{"name":"IMadeDis-0.3.0-Android.apk","browser_download_url":"u3","size":1}]},
      {"tag_name":"v0.2.1","name":"0.2.1","draft":false,"prerelease":true,"body":"## New\n- **thing**","assets":[{"name":"IMadeDis-0.2.1-Android.apk","browser_download_url":"u21","size":5}]},
      {"tag_name":"v0.2.0","name":"0.2.0","draft":false,"prerelease":false,"assets":[{"name":"IMadeDis-0.2.0-Android.apk","browser_download_url":"u2","size":4},{"name":"IMadeDis-0.2.0-x86_64.AppImage","browser_download_url":"a2","size":9}]},
      {"tag_name":"v0.1.0","name":"0.1.0","draft":false,"prerelease":true,"assets":[]}
    ]"""

    @Test fun channelsAndDrafts() {
        val rs = Updates.parse(json)
        assertEquals(listOf("0.2.1", "0.2.0", "0.1.0"), rs.map { it.version })
        val apk: (Updates.Release) -> Updates.Asset? = { r -> r.assets.firstOrNull { it.name.endsWith(".apk") } }
        assertEquals("0.2.1", Updates.newest(rs, "0.1.0", Updates.EXPERIMENTAL, apk)?.first?.version)
        assertEquals("0.2.0", Updates.newest(rs, "0.1.0", Updates.STABLE, apk)?.first?.version)
        assertNull(Updates.newest(rs, "0.2.1", Updates.EXPERIMENTAL, apk))
        // no file for this build in the newer release: the one that has it
        val appImage: (Updates.Release) -> Updates.Asset? = { r -> r.assets.firstOrNull { it.name.endsWith(".AppImage") } }
        assertEquals("a2", Updates.newest(rs, "0.1.0", Updates.EXPERIMENTAL, appImage)?.second?.url)
        // default channel: experimental below 1.0, stable after
        assertEquals(Updates.EXPERIMENTAL, Updates.channel(JSONObject(), "0.1.0"))
        assertEquals(Updates.STABLE, Updates.channel(JSONObject(), "1.2.0"))
        assertEquals(Updates.STABLE, Updates.channel(JSONObject("""{"updateChannel":"stable"}"""), "0.1.0"))
        assertEquals("New\n- thing", Updates.shortNotes(rs[0].notes))
    }

    @Test fun dueOnlyWhenAutomatic() {
        assertTrue(Updates.notAsked(JSONObject()))
        assertTrue(!Updates.due(JSONObject("""{"updateCheck":"manual"}"""), 1_000_000_000_000))
        assertTrue(Updates.due(JSONObject("""{"updateCheck":"auto","updateLastCheck":0}"""), 1_000_000_000_000))
        assertTrue(!Updates.due(JSONObject("""{"updateCheck":"auto","updateLastCheck":999999999999}"""), 1_000_000_000_000))
    }

    // made with: openssl pkeyutl -sign -rawin (see Ed25519Test)
    private val key = "bb80d3cd73a66a18bf3818ff6b91f5667e35b69ab92908ab7331e90bfb1d2c5b"
    private val sums = hex("323466306331356132373636336138343937383839636166386635353333333163306266663430636566326533623635663232386236373236636138346135302020494d6164654469732d302e322e302d416e64726f69642e61706b0a386234303865643638646664353664353033373532666632656532656362336330666661353561323666366661313037626434343434633339343365653665312020494d6164654469732d302e322e302d7838365f36342e417070496d6167650a")
    private val sig = hex("65f9219e043c9d814db9eb8ccba9c12d3d22cdc2d9672b5bba7cb2407425c8f3c14b22abf8a7ee8437ae985a92c0fd1c304c1b4fe16beb2316447e668e366201")

    @Test fun signedChecksums() {
        val m = assertNotNull(Updates.signedSums(sums, sig, key))
        assertEquals("24f0c15a27663a8497889caf8f553331c0bff40cef2e3b65f228b6726ca84a50", m["IMadeDis-0.2.0-Android.apk"])
        assertEquals(2, m.size)
        // a changed list, a wrong key, a missing key: refused
        val changed = sums.copyOf(); changed[3] = (changed[3].toInt() xor 1).toByte()
        assertNull(Updates.signedSums(changed, sig, key))
        assertNull(Updates.signedSums(sums, sig, key.replaceRange(0, 2, if (key.startsWith("00")) "01" else "00")))
        assertNull(Updates.signedSums(sums, sig, ""))
    }
}
