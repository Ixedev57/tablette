package fr.ixedev.tablette

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.webkit.WebView
import android.widget.Toast

/** Écran d'accueil : remplace le bureau Android. */
class MainActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Watchdog.start(this)
        web = WebView(this)
        Ui.setupWebView(web)
        web.addJavascriptInterface(Bridge(this, web), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/home/index.html")
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
        web.onResume()
        web.evaluateJavascript("window.onAppResume && onAppResume()", null)
        Kiosk.enter(this)
        // Le bouton rond passe par le service d'accessibilité : un bandeau sur l'accueil invite à l'activer
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("androidMode", false)) {
            // Demandé depuis le menu de droite : on sort du mode système et on ouvre Android
            Kiosk.leave(this)
            Kiosk.skipOnce = true
            Apps.androidMode(this)
        }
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

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Sur l'accueil, le bouton retour ne fait rien
    }
}
