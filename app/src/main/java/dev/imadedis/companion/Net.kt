package dev.imadedis.companion

import android.content.Context
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

data class Address(val kind: String, val ip: String)

object Net {
    /**
     * IPv4 addresses worth showing. Tailscale uses the CGNAT range 100.64.0.0/10 on a tun
     * interface; Wi-Fi is wlan*. Anything else non-loopback is listed as "LAN".
     */
    fun addresses(): List<Address> {
        val out = ArrayList<Address>()
        val ifaces = try { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() } catch (_: Exception) { emptyList() }
        for (ni in ifaces) {
            if (!ni.isUp || ni.isLoopback) continue
            for (a in ni.inetAddresses.toList()) {
                if (a !is Inet4Address || a.isLoopbackAddress) continue
                val ip = a.hostAddress ?: continue
                val kind = when {
                    isTailscale(a) -> "Tailscale"
                    ni.name.startsWith("wlan") -> "Wi-Fi"
                    else -> "LAN"
                }
                out += Address(kind, ip)
            }
        }
        val order = listOf("Tailscale", "Wi-Fi", "LAN")
        return out.sortedBy { order.indexOf(it.kind) }
    }

    private fun isTailscale(a: Inet4Address): Boolean {
        val b = a.address
        val first = b[0].toInt() and 0xff
        val second = b[1].toInt() and 0xff
        return first == 100 && second in 64..127
    }
}

/** Persistent settings. The password is generated once and kept until the user changes it. */
object Prefs {
    const val USER = "imadedis"
    const val PORT = 8123
    private const val FILE = "companion"
    private const val KEY_PASSWORD = "password"
    private const val KEY_LOGIN = "loginKey"

    fun password(ctx: Context): String {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        p.getString(KEY_PASSWORD, null)?.let { return it }
        val fresh = randomPassword()
        p.edit().putString(KEY_PASSWORD, fresh).apply()
        return fresh
    }

    /** Renews the password and the sign-in key, so every signed-in browser has to sign in again. */
    fun resetPassword(ctx: Context): String {
        val fresh = randomPassword()
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_PASSWORD, fresh)
            .putString(KEY_LOGIN, randomKey()).apply()
        return fresh
    }

    /** The user's own ScreenScraper account (optional; raises their limits). App-private, not in IMadeDis/. */
    fun ssUser(ctx: Context): String? = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("ssUser", null)?.ifBlank { null }
    fun ssPassword(ctx: Context): String? = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("ssPassword", null)?.ifBlank { null }
    fun setSsAccount(ctx: Context, user: String?, password: String?) {
        val e = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        if (user.isNullOrBlank()) e.remove("ssUser").remove("ssPassword")
        else { e.putString("ssUser", user.trim()); if (password != null) e.putString("ssPassword", password) }
        e.apply()
    }

    /** Long random key behind sign-in links and QR codes (http://<ip>:8123/?key=...). */
    fun loginKey(ctx: Context): String {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        p.getString(KEY_LOGIN, null)?.let { return it }
        return randomKey().also { p.edit().putString(KEY_LOGIN, it).apply() }
    }

    private fun randomKey(): String {
        val alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..24).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("")
    }

    private fun randomPassword(): String {
        // No look-alike characters, so it is easy to type from the handheld's screen.
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..10).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("")
    }
}
