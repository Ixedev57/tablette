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
    private var askedOverlay = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        Ui.setupWebView(web)
        web.addJavascriptInterface(Bridge(this, web), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/home/index.html")
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
        web.evaluateJavascript("window.onAppResume && onAppResume()", null)
        if (Settings.canDrawOverlays(this)) {
            OverlayService.send(this, OverlayService.ACTION_START)
        } else if (!askedOverlay) {
            askedOverlay = true
            Toast.makeText(this, "Autorise « Tablette » à s'afficher par-dessus les autres applis, pour le bouton rond", Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) { }
        }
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
