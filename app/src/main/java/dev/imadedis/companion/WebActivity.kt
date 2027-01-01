package dev.imadedis.companion

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.os.Bundle
import dev.imadedis.Log
import android.webkit.ConsoleMessage
import android.webkit.HttpAuthHandler
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * IMadeDis Web on the handheld itself: the companion page in a WebView, signed in automatically.
 * Page script messages and errors go to logcat (tag IndIMadeDisWeb).
 */
class WebActivity : Activity() {
    private companion object { const val PICK = 7 }
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        // only this in-app browser has "Exit": back to the IMadeDis Web panel in the launcher
        web.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun exit() { runOnUiThread { finish() } }
        }, "IMadeDisApp")
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                if (host == "127.0.0.1") handler.proceed(Prefs.USER, Prefs.password(this@WebActivity)) else handler.cancel()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // <input type=file> (adding wallpapers, label art): hand it to Android's file picker
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                pending?.onReceiveValue(null)
                pending = callback
                return try { startActivityForResult(params.createIntent(), PICK); true }
                catch (e: Exception) { pending = null; callback.onReceiveValue(null); false }
            }

            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                Log.i("IndIMadeDisWeb", "${m.messageLevel()} ${m.sourceId()}:${m.lineNumber()} ${m.message()}")
                return true
            }
        }
        setContentView(web)
        // the page loads in onStart, once the server is up
    }

    private var pending: ValueCallback<Array<Uri>>? = null

    // IMadeDis Web runs while this browser is open (on demand); the server lives in the same process
    private var loaded = false
    override fun onStart() {
        super.onStart()
        Thread {
            IMadeDisWeb.acquire(this, "browser")
            runOnUiThread { if (!loaded) { loaded = true; web.loadUrl("http://127.0.0.1:${Prefs.PORT}/") } }
        }.start()
    }
    override fun onStop() { Thread { IMadeDisWeb.release(this, "browser") }.start(); super.onStop() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != PICK) return super.onActivityResult(requestCode, resultCode, data)
        pending?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
        pending = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
}
