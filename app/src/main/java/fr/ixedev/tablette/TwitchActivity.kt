package fr.ixedev.tablette

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView

/**
 * Twitch : listes en HTML, lecture dans PlayerActivity (moteur VLC).
 * L'appli Twitch officielle et le site ne marchent pas sur ce PC (décodage vidéo d'Android).
 */
class TwitchActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        Ui.setupWebView(web)
        web.addJavascriptInterface(Bridge(this, web), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/twitch/index.html")
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
        web.onResume()
        web.evaluateJavascript("window.onAppResume && onAppResume()", null)
    }

    override fun onPause() {
        web.evaluateJavascript("window.onAppPause && onAppPause()", null)
        web.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Ui.immersive(this)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.goBack ? goBack() : false") { r ->
            if (r != "true") finish()
        }
    }
}
