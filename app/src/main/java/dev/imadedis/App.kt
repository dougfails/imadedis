package dev.imadedis

import dev.imadedis.io.toShared
import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.os.Environment
import dev.imadedis.i18n.Tr
import dev.imadedis.launcher.IMadeDisData

/** Process start: translations first, so every screen and the IMadeDis Web server speak the chosen language. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.init(this)
        Log.i("IMadeDis", "start: version ${BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        Tr.init { p -> try { assets.open(p).bufferedReader().use { it.readText() } } catch (_: Exception) { null } }
        val data = IMadeDisData(Environment.getExternalStorageDirectory().toShared())
        applyLanguage(data)
        dev.imadedis.art.ArtSet.init(assets, try { data.settings().let { if (it.has("legacyArt")) it.optBoolean("legacyArt") else null } } catch (_: Exception) { null })
    }

    companion object {
        /** settings.json `language`: a code from [Tr.LANGUAGES], or empty = the device's language. */
        fun applyLanguage(data: IMadeDisData) {
            val chosen = try { data.settings().optString("language", "") } catch (_: Exception) { "" }
            Tr.use(chosen.ifEmpty { deviceLanguage() })
        }

        fun deviceLanguage(): String {
            val l = Resources.getSystem().configuration.locales[0]
            return Tr.forLocale(l.language, l.country)
        }
    }
}
