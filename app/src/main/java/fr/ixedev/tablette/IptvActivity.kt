package fr.ixedev.tablette

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView

/** Lecteur IPTV Xtream : listes en HTML, lecture dans PlayerActivity (moteur VLC). */
class IptvActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        Ui.setupWebView(web)
        web.addJavascriptInterface(Bridge(this, web), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/iptv/index.html")
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
        web.onResume()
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
        // La page gère le retour (catégorie → liste → quitter) ; elle répond "true" si elle l'a géré
        web.evaluateJavascript("window.goBack ? goBack() : false") { r ->
            if (r != "true") finish()
        }
    }
}
